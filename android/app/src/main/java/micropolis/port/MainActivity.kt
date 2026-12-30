package micropolis.port

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * First light: create the engine, generate a random city, then tick and redraw
 * on a timer. The sim runs on a dedicated thread; touch events are marshaled
 * to that thread as messages.
 */
class MainActivity : AppCompatActivity() {

    internal var handle: Long = 0L
    internal var currentTool = MOVE_TOOL      // start with no tool: one finger moves the map
    internal var lastToolUseMs = 0L           // for the idle fallback to Move (ui thread)
    internal var idleToMove = true            // Settings: drop the tool after IDLE_TO_MOVE_MS
    internal val moveItem by lazy { ToolItem(txt("Move", "Mover"), MOVE_TOOL, R.drawable.ic_move) }
    /** Once a second: drop an unused tool back to Move (Settings: idleToMove). */
    internal val idleCheck: Runnable = object : Runnable {
        override fun run() {
            if (idleToMove && currentTool != MOVE_TOOL &&
                android.os.SystemClock.uptimeMillis() - lastToolUseMs > IDLE_TO_MOVE_MS) selectTool(MOVE_TOOL)
            ui.postDelayed(this, 1000)
        }
    }
    internal lateinit var mapView: MapView
    internal lateinit var buf: ShortArray
    internal lateinit var sim: Handler
    internal lateinit var ui: Handler
    internal lateinit var sfx: SoundFx
    internal val statsBuf = IntArray(10)
    @Volatile internal var speed = 2   // 0=Pause 1=Slow 2=Med 3=Fast 4=Turbo
    internal var lastRunSpeed = 2
    internal val speedNames = arrayOf(txt("Pause", "Pausa"), txt("Slow", "Lento"), txt("Med", "Normal"), txt("Fast", "Rápido"), txt("Turbo", "Turbo"))
    // Engine ticks per second per UI speed. The engine always runs at its speed 3 (one
    // simulate() per tick), so the tick rate sets both the sim pace and how fast sprites
    // move, as in the original game. Sim pace matches the engine's own Slow/Med/Fast
    // frame-skip (every 5th / 3rd / every tick at 30 fps); Turbo ≈ 210 steps/s.
    internal val ticksPerSecond = doubleArrayOf(0.0, 6.0, 10.0, 30.0, 210.0)
    internal var tickDebt = 0.0   // fractional ticks carried to the next frame (sim thread)
    internal val taxRates = intArrayOf(0, 5, 7, 9, 12, 15, 20)
    internal var taxIdx = 2   // start at 7%
    internal val autosavePath by lazy { java.io.File(filesDir, "autosave.cty").absolutePath }
    internal val messageLogFile by lazy { java.io.File(filesDir, "messages.json") }
    @Volatile internal var messageLogSnapshot: String? = null   // last JSON saveMessageLog() wrote (ui thread); publicAutosave (sim thread) reads it, up to 30 s stale
    internal val prefs by lazy { getSharedPreferences("micropolis", MODE_PRIVATE) }
    internal fun sanitize(name: String) = name.trim().replace(Regex("[^\\p{L}\\p{M}\\p{N} _-]"), "").ifEmpty { "City" }
    internal var cityName: String = txt("My City", "Mi ciudad")
    @Volatile internal var cityReady = false      // true once a city exists (guard autosave)
    internal var lastAutosaveMs = 0L          // internal resume file (autosave.cty), every 30 s
    internal var lastPublicAutosaveMs = 0L    // timestamped autosave in Documents/Andropolis, every 5 min
    internal var pickerResume: () -> Unit = {}
    internal var disasterFreq = 2                                  // 0 Off, 1 Rare, 2 Normal, 3 Frequent
    internal val disasterFreqNames = arrayOf(txt("Off", "No"), txt("Rare", "Pocos"), txt("Normal", "Normal"), txt("Frequent", "Muchos"))
    internal var lastDisasterMonth = -1
    internal val random = java.util.Random()

    // Load / Save-as go through the system file picker (see CitySaves).
    internal val loadPicker = registerForActivityResult(CitySaves.OpenCity()) { uri ->
        if (uri != null) {
            val name = CitySaves.cityNameFor(this, uri)
            cityName = name; prefs.edit().putString("cityName", name).apply(); toolbar.title = name
            sim.post {
                val tmp = CitySaves.tempFile(this)
                CitySaves.copyFromUri(this, uri, tmp)
                MicropolisNative.loadCity(handle, tmp.absolutePath)
                restoreScenario(name)
                resetReportBaselines()
                MicropolisNative.saveCity(handle, autosavePath)   // make restore-on-launch match
                val json = CitySaves.readSideFile(this, uri)
                ui.post {
                    resetHistoryAndMessages()                      // undo/messages do not cross cities
                    if (json != null) { applyMessageLogJson(json); saveMessageLog() }
                }
            }
            showBanner(txt("Loaded “$name”", "Cargada “$name”"))
        }
        pickerResume()
    }
    internal val savePicker = registerForActivityResult(CitySaves.SaveCity()) { uri ->
        if (uri != null) {
            val name = CitySaves.cityNameFor(this, uri)
            cityName = name; prefs.edit().putString("cityName", name).apply(); toolbar.title = name
            val json = messageLogJson()
            sim.post {
                val tmp = CitySaves.tempFile(this)
                MicropolisNative.saveCity(handle, tmp.absolutePath)
                rememberScenario(name)
                CitySaves.copyToUri(this, tmp, uri)
                CitySaves.writeSideFile(this, uri, json)
                MicropolisNative.saveCity(handle, autosavePath)
            }
            showBanner(txt("Saved “$name”", "Guardada “$name”"))
        }
        pickerResume()
    }

    // Per-build undo: each stroke records the tiles it changed and what it cost.
    internal val undoStack = ArrayDeque<BuildEdit>()   // newest last (ui thread)
    internal val redoStack = ArrayDeque<BuildEdit>()
    internal val undoCap = 24
    internal val strokeBefore = ShortArray(120 * 100)  // map at stroke start (sim thread)
    internal var strokeFundsBefore = 0                 // sim thread
    internal var strokeMinX = Int.MAX_VALUE; internal var strokeMinY = Int.MAX_VALUE
    internal var strokeMaxX = -1; internal var strokeMaxY = -1
    internal var currentOverlay = 0
    internal val emergencies = Emergencies()     // sim thread
    internal val overlayBuf = ByteArray(120 * 100)
    internal val overlayNames = arrayOf(txt("Off", "Ninguno"), txt("Population", "Población"), txt("Traffic", "Tráfico"), txt("Pollution", "Polución"), txt("Land value", "Suelo"), txt("Crime", "Delitos"), txt("Growth", "Crecimiento"), txt("Power", "Energía"), txt("Fire", "Bomberos"), txt("Police", "Policía"))
    internal lateinit var overlayLegend: OverlayLegend
    internal var annualReportEnabled = true
    @Volatile internal var lastReportYear = -1
    @Volatile internal var lastReportFunds = -1        // for the annual-report funds delta
    @Volatile internal var lastReportApproval = -1     // for the annual-report approval delta
    @Volatile internal var lastReportPop = -1          // for the annual-report population delta
    @Volatile internal var yearRolledSinceLoad = false // engine's cityPopDelta is bogus until this is true
    internal var minimapNav = true           // Settings (default on): minimap navigation mode
    internal var autoGoto = true             // Settings: jump the map to events as they happen
    internal val navZoom = 5f                 // fixed zoom when minimap navigation is on
    internal val eventBuf = IntArray(9)
    internal lateinit var messageBanner: TextView
    internal val bannerHide = Runnable { messageBanner.visibility = View.GONE; viewBeforeJump = null }
    internal var lastEventTile: Pair<Int, Int>? = null
    internal var viewBeforeJump: FloatArray? = null
    internal val messageLog = ArrayDeque<LogEntry>()
    internal val messageText = GameText.messages
    // engine gToolSize, index = tool value; default 1 for anything past the table
    internal val toolFootprints = intArrayOf(3,3,3,3, 3,1,1,1, 1,1,4,1, 4,4,4,6, 1,1,1,1)
    internal fun footprintOf(tool: Int) = toolFootprints.getOrElse(tool) { 1 }
    // engine gCostOf, index = tool value
    internal val toolCosts = intArrayOf(100,100,100,500, 500,0,5,1, 20,10,5000,10, 3000,3000,5000,10000, 100,0,0,0)
    internal fun costOf(tool: Int) = toolCosts.getOrElse(tool) { 0 }
    // history graph colors and labels (res, com, ind, money, crime, poll)
    internal val histColors = intArrayOf(0xFF4CAF50.toInt(), 0xFF42A5F5.toInt(), 0xFFF5A623.toInt(),
        0xFFEEF2F6.toInt(), 0xFFE5533D.toInt(), 0xFF9C6ADE.toInt())   // money = white (distinct from residential green)
    internal val histVisible = BooleanArray(6) { true }   // graph line toggles (persist while app runs)
    internal val histNames = arrayOf(txt("Residential", "Residencial"), txt("Commercial", "Comercial"), txt("Industrial", "Industrial"), txt("Money", "Dinero"), txt("Crime", "Delitos"), txt("Pollution", "Polución"))
    internal lateinit var topBar: LinearLayout
    internal lateinit var toolbar: com.google.android.material.appbar.MaterialToolbar
    @Volatile internal var simSuspended = false   // true while background play owns the city
    internal var dateText = ""                 // "Nov 2186", shown in the toolbar subtitle
    internal lateinit var fundsValue: android.widget.TextView
    internal lateinit var popValue: android.widget.TextView
    internal lateinit var scoreValue: android.widget.TextView
    internal lateinit var minimap: MinimapView
    internal lateinit var undoBtn: View                 // BottomBar.kt
    internal lateinit var toolFab: com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
    internal lateinit var dropToolFab: View             // small ✕ above the tool FAB; hidden in Move
    internal lateinit var simState: TextView
    internal lateinit var overlayState: TextView
    internal lateinit var mapContainer: android.widget.FrameLayout

    // Road / rail / wire draw straight axis-locked lines when dragged.
    internal fun isStraightLineTool(tool: Int) = tool == 6 || tool == 8 || tool == 9
    internal val toolCategories = linkedMapOf(
        txt("Terrain", "Terreno") to listOf(ToolItem(txt("Water", "Agua"), 17, R.drawable.ic_seaport), ToolItem(txt("Land", "Tierra"), 18, R.drawable.ic_bulldozer), ToolItem(txt("Forest", "Bosque"), 19, R.drawable.ic_park)),
        txt("Zones", "Zonas") to listOf(ToolItem(txt("Residential", "Viviendas"), 0, R.drawable.ic_residential), ToolItem(txt("Commercial", "Comercios"), 1, R.drawable.ic_commercial), ToolItem(txt("Industrial", "Industria"), 2, R.drawable.ic_industrial), ToolItem(txt("Park", "Parque"), 11, R.drawable.ic_park)),
        txt("Transport", "Transporte") to listOf(ToolItem(txt("Road", "Carretera"), 9, R.drawable.ic_road), ToolItem(txt("Rail", "Tren"), 8, R.drawable.ic_rail), ToolItem(txt("Wire", "Cable"), 6, R.drawable.ic_wire), ToolItem(txt("Bulldozer", "Demoler"), 7, R.drawable.ic_bulldozer)),
        txt("Services & Power", "Servicios y energía") to listOf(ToolItem(txt("Police", "Policía"), 4, R.drawable.ic_police), ToolItem(txt("Fire", "Bomberos"), 3, R.drawable.ic_fire), ToolItem(txt("Coal", "C. carbón"), 13, R.drawable.ic_coal), ToolItem(txt("Nuclear", "C. nuclear"), 14, R.drawable.ic_nuclear)),
        txt("Special", "Especiales") to listOf(ToolItem(txt("Stadium", "Estadio"), 10, R.drawable.ic_stadium), ToolItem(txt("Seaport", "Puerto"), 12, R.drawable.ic_seaport), ToolItem(txt("Airport", "Aeropuerto"), 15, R.drawable.ic_airport), ToolItem(txt("Query", "Consultar"), 5, R.drawable.ic_query))
    )
    internal val allTools by lazy { toolCategories.values.flatten() }




    internal val cityClassNames = arrayOf(txt("Village", "Aldea"), txt("Town", "Pueblo"), txt("City", "Ciudad"), txt("Capital", "Capital"), txt("Metropolis", "Metrópolis"), txt("Megalopolis", "Megalópolis"))

    internal val problemNames = arrayOf(txt("Crime", "Delincuencia"), txt("Pollution", "Polución"), txt("Housing", "Vivienda"), txt("Taxes", "Impuestos"), txt("Traffic", "Tráfico"), txt("Unemployment", "Paro"), txt("Fire", "Incendios"))
    internal val problemIcons = arrayOf("🚨", "☁", "🏠", "💰", "🚗", "👷", "🔥")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        java.io.File(filesDir, "undo").deleteRecursively()   // old whole-city undo snapshots (pre-052)
        loadMessageLog()   // restore message history from the last session (same city continuing)

        // Saves used to live in private storage (filesDir/city.cty, then filesDir/cities/).
        // Copy them once into the public Documents/Andropolis folder; leave the originals.
        if (!prefs.getBoolean("savesInDocuments", false)) {
            try {
                val legacy = java.io.File(filesDir, "city.cty")
                val alreadyCopied = java.io.File(filesDir, "cities/Saved city.cty").exists()   // task 050 did it
                if (legacy.exists() && !alreadyCopied) CitySaves.writePublic(this, legacy, "Saved city.cty")
                java.io.File(filesDir, "cities").listFiles { f: java.io.File -> f.name.endsWith(".cty") }
                    ?.forEach { CitySaves.writePublic(this, it, it.name) }
                prefs.edit().putBoolean("savesInDocuments", true).apply()
            } catch (e: Exception) { android.util.Log.w("Andropolis", "save migration failed", e) }
        }

        // Create sim thread with handler
        val simThread = HandlerThread("sim")
        simThread.start()
        sim = Handler(simThread.looper)
        ui = Handler(Looper.getMainLooper())

        buf = ShortArray(MicropolisNative.mapWidth() * MicropolisNative.mapHeight())
        buildLayout()
        mapView.zoomToFill()

        mapView.toolFootprint = footprintOf(currentTool)
        mapView.straightLineTool = isStraightLineTool(currentTool)
        updatePill()
        updateUndoButtons()

        // Set up annual report state
        annualReportEnabled = prefs.getBoolean("annualReport", true)
        disasterFreq = prefs.getInt("disasterFreq", 2)

        // Set up tap listener
        mapView.onStrokeStart = {
            sim.post {
                MicropolisNative.copyTiles(handle, strokeBefore)
                val s = IntArray(10); MicropolisNative.getStats(handle, s); strokeFundsBefore = s[1]
            }
            strokeMinX = Int.MAX_VALUE; strokeMinY = Int.MAX_VALUE; strokeMaxX = -1; strokeMaxY = -1
        }
        mapView.onTileTap = { tileX, tileY ->
            val tool = currentTool
            // grow the stroke's box by what this tool covers (footprint n > 1 anchors at x-1, y-1)
            val n = footprintOf(tool)
            val x0 = if (n > 1) tileX - 1 else tileX; val y0 = if (n > 1) tileY - 1 else tileY
            strokeMinX = minOf(strokeMinX, x0); strokeMinY = minOf(strokeMinY, y0)
            strokeMaxX = maxOf(strokeMaxX, x0 + n - 1); strokeMaxY = maxOf(strokeMaxY, y0 + n - 1)
            sim.post {
                val r = MicropolisNative.doTool(handle, tool, tileX, tileY)
                if (r == 1) ui.post { if (tool == 7) sfx.bulldoze() else sfx.build() }
            }
        }
        // One BuildEdit per build stroke drives Undo/Redo.
        mapView.onStrokeEnd = { built -> lastToolUseMs = android.os.SystemClock.uptimeMillis(); if (built) commitBuild() }
        // Wire minimap
        minimap.onTileSelected = { tx, ty ->
            mapView.centerOnTile(tx, ty)
            viewBeforeJump = null
        }
        mapView.onViewportChanged = { l, t, r, b -> minimap.setViewport(l, t, r, b) }
        mapView.onUserNavigate = { viewBeforeJump = null }
        idleToMove = prefs.getBoolean("idleToMove", true)
        ui.postDelayed(idleCheck, 1000)
        minimapNav = prefs.getBoolean("minimapNav", true)       // minimap navigation is the default
        autoGoto = prefs.getBoolean("autoGoto", true)
        applyMinimapMode()

        // Setup on sim thread
        sim.post {
            handle = MicropolisNative.create()
            MicropolisNative.init(handle)
            val hasSave = java.io.File(autosavePath).exists()
            if (hasSave) {
                MicropolisNative.loadCity(handle, autosavePath)
                restoreScenario(prefs.getString("cityName", txt("My City", "Mi ciudad")) ?: "")
                resetReportBaselines()
                cityReady = true
                ui.post {
                    cityName = prefs.getString("cityName", txt("My City", "Mi ciudad")) ?: txt("My City", "Mi ciudad")
                    toolbar.title = cityName
                }
            } else {
                MicropolisNative.generateRandomCity(handle)
                resetReportBaselines()
                cityReady = true
                ui.post {
                    promptCityName(isFirst = true)   // name a brand-new city
                }
            }
        }

        // Start tick loop on sim thread
        sfx = SoundFx(this)
        sfx.enabled = prefs.getBoolean("sound", true)
        sim.post({ tickLoop() })
        Notifier.ensureChannels(this)
        handleEventIntent(intent)
    }

    // The engine's zone-status values are 1-based indices into these tables (engine data
    // files stri.202 / stri.219): density 1-4, land value 5-8, crime 9-12,
    // pollution 13-16, growth 17-20.
    internal val zoneStatusWords = arrayOf(
        txt("Low", "Baja"),
        txt("Medium", "Media"),
        txt("High", "Alta"),
        txt("Very High", "Muy alta"),
        txt("Slum", "Marginal"),
        txt("Lower Class", "Clase baja"),
        txt("Middle Class", "Clase media"),
        txt("High", "Alta"),
        txt("Safe", "Segura"),
        txt("Light", "Poca"),
        txt("Moderate", "Moderada"),
        txt("Dangerous", "Peligrosa"),
        txt("None", "Nada"),
        txt("Moderate", "Moderada"),
        txt("Heavy", "Mucha"),
        txt("Very Heavy", "Muchísima"),
        txt("Declining", "En declive"),
        txt("Stable", "Estable"),
        txt("Slow Growth", "Crece despacio"),
        txt("Fast Growth", "Crece rápido"))
    internal val tileCategoryNames = arrayOf(
        txt("Clear", "Terreno libre"),
        txt("Water", "Agua"),
        txt("Trees", "Árboles"),
        txt("Rubble", "Escombros"),
        txt("Flood", "Inundación"),
        txt("Radioactive Waste", "Residuos radiactivos"),
        txt("Fire", "Fuego"),
        txt("Road", "Carretera"),
        txt("Power", "Cable"),
        txt("Rail", "Tren"),
        txt("Residential", "Viviendas"),
        txt("Commercial", "Comercios"),
        txt("Industrial", "Industria"),
        txt("Seaport", "Puerto"),
        txt("Airport", "Aeropuerto"),
        txt("Coal Power", "Central de carbón"),
        txt("Fire Department", "Parque de bomberos"),
        txt("Police Department", "Comisaría"),
        txt("Stadium", "Estadio"),
        txt("Nuclear Power", "Central nuclear"),
        txt("Draw Bridge", "Puente levadizo"),
        txt("Radar Dish", "Radar"),
        txt("Fountain", "Fuente"),
        txt("Industrial", "Industria"),
        txt("Stadium", "Estadio"),
        txt("Draw Bridge", "Puente levadizo"),
        txt("Nuclear Waste", "Residuos nucleares"))
    override fun onPause() {
        super.onPause()
        saveMessageLog()
        if (cityReady && handle != 0L) sim.post {
            MicropolisNative.saveCity(handle, autosavePath)
            rememberScenario()
            // leaving the app: also keep a timestamped autosave (at most one a minute)
            if (android.os.SystemClock.uptimeMillis() - lastPublicAutosaveMs > 60_000L) publicAutosave()
        }
    }

    override fun onStop() {
        super.onStop()
        startBackgroundPlay()
    }

    override fun onStart() {
        super.onStart()
        resumeFromBackgroundPlay()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleEventIntent(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        sfx.release()
        ui.removeCallbacksAndMessages(null)
        sim.post {
            if (handle != 0L) {
                MicropolisNative.destroy(handle)
                handle = 0L
            }
        }
        sim.looper.quitSafely()
    }

}


// Small UI/data types shared by the MainActivity extension files.
internal class BuildEdit(val idx: IntArray, val before: ShortArray, val after: ShortArray, val cost: Int)
internal class LogEntry(val date: String, val text: String, val x: Int, val y: Int)
data class ToolItem(val label: String, val value: Int, val icon: Int)
class PanelTab(val title: String, val glyph: String = "", val build: () -> View)
internal class CardHandle(val view: LinearLayout, val setSelected: (Boolean) -> Unit)

/** "No tool": one finger moves the map. */
const val MOVE_TOOL = -1
/** With a tool selected and the map untouched this long, fall back to Move. */
const val IDLE_TO_MOVE_MS = 15_000L

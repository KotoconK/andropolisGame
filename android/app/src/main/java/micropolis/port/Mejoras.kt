package micropolis.port

import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

// Emergency services: running the vehicles, paid upgrades, and remembering a scenario.
// Extension functions on MainActivity; state lives in MainActivity.kt.

private val UPGRADE_COST = intArrayOf(2_000, 5_000)       // to level 2, to level 3
private val UPKEEP = intArrayOf(0, 200, 500)              // per year, by level
private const val SPRITE_MONSTER = 5

private fun MainActivity.levelKey(kind: Int) = "level${kind}_$cityName"

internal fun MainActivity.serviceLevel(kind: Int) = prefs.getInt(levelKey(kind), 1).coerceIn(1, 3)

/** A brand-new city starts at level 1, even if an older one had the same name. */
internal fun MainActivity.resetServiceLevels() {
    prefs.edit().remove(levelKey(VEHICLE_FIRE)).remove(levelKey(VEHICLE_POLICE)).apply()
}

/** Sim thread, after the engine ticks: move the vehicles and apply what they did. */
internal fun MainActivity.runEmergencies(ticks: Int, sprites: IntArray, spriteCount: Int) {
    var monster = -1
    for (i in 0 until spriteCount) if (sprites[i * 4] == SPRITE_MONSTER) {
        val x = ((sprites[i * 4 + 2] + 24) / 16).coerceIn(0, MAP_COLS - 1)     // the image is 48x48
        val y = ((sprites[i * 4 + 3] + 24) / 16).coerceIn(0, MAP_ROWS - 1)
        monster = x * MAP_ROWS + y
    }
    val result = emergencies.step(buf, ticks, serviceLevel(VEHICLE_FIRE), serviceLevel(VEHICLE_POLICE), monster)
    for (i in result.extinguished) {
        val rubble = (44 + random.nextInt(4)) or 0x1000              // RUBBLE, can be bulldozed
        buf[i] = rubble.toShort()
        MicropolisNative.setTile(handle, i / MAP_ROWS, i % MAP_ROWS, rubble)
    }
    if (result.repelMonster) {
        MicropolisNative.repelMonster(handle)
        ui.post { showBanner(txt("🚓  The police drove the monster away!", "🚓  ¡La policía ha espantado al monstruo!")) }
    }
    if (result.dispatched) ui.post { sfx.engineSound(0) }            // siren
}

/** Sim thread: [kind, x, y, horizontal] per vehicle, in tiles, smoothed between tiles. */
internal fun MainActivity.vehicleSnapshot(): FloatArray {
    val out = FloatArray(emergencies.vehicles.size * 4)
    emergencies.vehicles.forEachIndexed { n, v ->
        val a = v.tile
        val b = if (v.arrived) a else v.path[v.at + 1]
        val f = v.progress.toFloat() / emergencies.ticksPerTile(serviceLevel(v.kind))
        out[n * 4] = v.kind.toFloat()
        out[n * 4 + 1] = a / MAP_ROWS + (b / MAP_ROWS - a / MAP_ROWS) * f
        out[n * 4 + 2] = a % MAP_ROWS + (b % MAP_ROWS - a % MAP_ROWS) * f
        val other = if (!v.arrived) b else if (v.at > 0) v.path[v.at - 1] else a
        out[n * 4 + 3] = if (other / MAP_ROWS != a / MAP_ROWS) 1f else 0f
    }
    return out
}

/** Sim thread, once per new year: pay for the upgraded services. */
internal fun MainActivity.payServiceUpkeep() {
    val cost = UPKEEP[serviceLevel(VEHICLE_FIRE) - 1] + UPKEEP[serviceLevel(VEHICLE_POLICE) - 1]
    if (cost == 0) return
    val s = IntArray(10); MicropolisNative.getStats(handle, s)
    MicropolisNative.setFunds(handle, (s[1] - cost).coerceAtLeast(0))
}

/** City → Services tab. */
internal fun MainActivity.servicesTab(): View {
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun text(s: String, size: Float, color: Int) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); setPadding(0, dp(4), 0, dp(4))
    }
    fun service(kind: Int, title: String, effect: String) {
        val name = text("", 15f, 0xFFEEF2F6.toInt())
        val button = Button(this).apply {
            background = roundedBg(0xFFF5A623.toInt(), 12); setTextColor(0xFF1A1207.toInt()); stateListAnimator = null
        }
        fun refresh() {
            val level = serviceLevel(kind)
            name.text = "$title · " + txt("level", "nivel") + " $level/3 · $" + UPKEEP[level - 1] + txt("/year", "/año")
            button.isEnabled = level < 3
            button.alpha = if (level < 3) 1f else 0.4f
            button.text = if (level >= 3) txt("Maximum level", "Nivel máximo")
                else txt("Upgrade", "Mejorar") + " · $" + UPGRADE_COST[level - 1]
        }
        button.setOnClickListener {
            val level = serviceLevel(kind)
            if (level >= 3) return@setOnClickListener
            val cost = UPGRADE_COST[level - 1]
            button.isEnabled = false
            val key = levelKey(kind)
            sim.post {
                val s = IntArray(10); MicropolisNative.getStats(handle, s)
                val paid = s[1] >= cost
                if (paid) MicropolisNative.setFunds(handle, s[1] - cost)
                ui.post {
                    if (paid) prefs.edit().putInt(key, level + 1).apply()
                    else showBanner(txt("Not enough money", "No tienes dinero suficiente"))
                    refresh()
                }
            }
        }
        refresh()
        col.addView(name)
        col.addView(text(effect, 12f, 0xFF9AA7B4.toInt()))
        col.addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(16) })
    }
    service(VEHICLE_FIRE, txt("Fire department", "Bomberos"),
        txt("Trucks leave each fire station by road. Each level: one more truck per station, faster.",
            "Los camiones salen de cada parque por carretera. Cada nivel: un camión más por parque y más rápido."))
    service(VEHICLE_POLICE, txt("Police", "Policía"),
        txt("From level 2, patrol cars chase the monster and can drive it away.",
            "Desde el nivel 2, las patrullas persiguen al monstruo y pueden espantarlo."))
    return col
}

// ---- Scenarios: the .cty file does not store them, so keep the engine's state per city name.

private fun scenarioKey(city: String) = "scenario_$city"

/** Sim thread, next to every save. Clears the entry for a city that is not a scenario. */
internal fun MainActivity.rememberScenario(city: String = cityName) {
    val s = IntArray(5); MicropolisNative.getScenario(handle, s)
    val edit = prefs.edit()
    if (s[0] == 0) edit.remove(scenarioKey(city)) else edit.putString(scenarioKey(city), s.joinToString(","))
    edit.apply()
}

/** Sim thread, after loading a save. */
internal fun MainActivity.restoreScenario(city: String = cityName) {
    val s = prefs.getString(scenarioKey(city), null)?.split(",")?.mapNotNull { it.toIntOrNull() } ?: return
    if (s.size == 5) MicropolisNative.setScenario(handle, s.toIntArray())
}

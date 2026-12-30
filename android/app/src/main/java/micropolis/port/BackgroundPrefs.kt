package micropolis.port

import android.content.SharedPreferences

/** Settings for background play (DESIGN.md §12). Task 055 shows them; 056/057 read them. */
object BackgroundPrefs {
    const val KEY_ENABLED = "bgEnabled"
    const val KEY_PACE = "bgPace"                     // index into PACE_YEARS_PER_HOUR
    val PACE_YEARS_PER_HOUR = intArrayOf(5, 10, 25, 50, 100)
    const val DEFAULT_PACE = 1                        // 10 game-years per hour

    /** Event groups: id (used in pref keys), title, description, default notify, default pause. */
    class Group(val id: String, val title: String, val desc: String, val notify: Boolean, val pause: Boolean)
    val GROUPS = listOf(
        Group("disasters",  txt("Natural disasters", "Desastres naturales"), txt("Fire, flood, tornado, earthquake, monster.", "Incendio, inundación, tornado, terremoto, monstruo."),                 true, true),
        Group("accidents",  txt("Accidents", "Accidentes"),         txt("Plane, ship, train or helicopter crash; explosion; meltdown; riots.", "Accidente de avión, barco, tren o helicóptero; explosión; fusión; disturbios."), true, true),
        Group("newYear",    txt("New year", "Año nuevo"),          txt("The annual report is ready.", "El informe anual está listo."),                                 true, false),
        Group("pollution",  txt("Pollution & crime", "Polución y delitos"), txt("Pollution or crime is very high.", "La polución o la delincuencia son muy altas."),                            true, false),
        Group("traffic",    txt("Traffic", "Tráfico"),           txt("Traffic jams.", "Atascos."),                                               true, false),
        Group("power",      txt("Power", "Energía"),             txt("Blackouts or brownouts: build more power.", "Apagones: construye más centrales."),                   true, false),
        Group("money",      txt("Money & jobs", "Dinero y empleo"),      txt("Taxes too high, unemployment, or the city is broke.", "Impuestos altos, paro o bancarrota."),         true, false),
        Group("milestones", txt("Milestones", "Logros"),        txt("Your city reaches a new size: town, city, capital, …", "Tu ciudad sube de categoría: pueblo, ciudad, capital…"),       true, false),
    )

    fun notifyKey(g: Group) = "bgNotify_${g.id}"
    fun pauseKey(g: Group) = "bgPause_${g.id}"

    fun enabled(p: SharedPreferences) = p.getBoolean(KEY_ENABLED, false)
    fun paceIndex(p: SharedPreferences) = p.getInt(KEY_PACE, DEFAULT_PACE).coerceIn(0, PACE_YEARS_PER_HOUR.size - 1)
    fun notify(p: SharedPreferences, g: Group) = p.getBoolean(notifyKey(g), g.notify)
    fun pause(p: SharedPreferences, g: Group) = p.getBoolean(pauseKey(g), g.pause)
}

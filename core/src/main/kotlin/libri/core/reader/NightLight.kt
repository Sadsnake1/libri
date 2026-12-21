package libri.core.reader

import libri.core.util.Record

/** The night light's strength (0 to 100) the first time it is turned on. */
const val FIRST_WARMTH = 40

/** The night light's settings: one set for light themes, one for dark; the colors on screen pick the set in use. */
data class NightLight(
    val on: Boolean,
    /** Its strength, 0 to 100 in steps of 1, kept while it is off. */
    val level: Int,
) {
    fun toJson(): Map<String, Any?> = linkedMapOf("on" to on, "level" to level)
}

data class NightLights(val light: NightLight, val dark: NightLight) {
    fun toJson(): Map<String, Any?> = linkedMapOf("light" to light.toJson(), "dark" to dark.toJson())
}

private val OFF = NightLight(on = false, level = 0)
val DEFAULT_NIGHT_LIGHTS = NightLights(light = OFF, dark = OFF)

fun nightLightOf(lights: NightLights, dark: Boolean): NightLight = if (dark) lights.dark else lights.light

/** The sets with the given fields changed in the one in use. */
fun withNightLight(lights: NightLights, dark: Boolean, on: Boolean? = null, level: Int? = null): NightLights {
    fun changed(l: NightLight) = NightLight(on = on ?: l.on, level = level ?: l.level)
    return if (dark) lights.copy(dark = changed(lights.dark)) else lights.copy(light = changed(lights.light))
}

fun nightLightLevel(light: NightLight): Int = if (light.on) light.level else 0

/** Whether the night light warms a dark page, or a light one: what the light key's icon says. */
fun nightLightShows(lights: NightLights, dark: Boolean): Boolean = nightLightLevel(nightLightOf(lights, dark)) > 0

/** [nightLightShows] for the page these settings put on: asked of them alone, never of colors still to be repainted. */
fun nightLightOnPage(s: AppSettings): Boolean = nightLightShows(s.nightLights, themeOf(s).dark)

private fun parseLevel(value: Any?): Int {
    val n = (value as? Number)?.toDouble() ?: return 0
    return if (n.isFinite()) Math.round(n).coerceIn(0L, 100L).toInt() else 0
}

private fun parseNightLight(value: Any?, fallback: NightLight): NightLight {
    val v = value as? Map<*, *> ?: return fallback
    return NightLight(on = v["on"] == true, level = parseLevel(v["level"]))
}

/** The sets as stored. Older settings keep one for both: `blueLight` (strength) and `nightLight` (switch, off at 0). */
fun parseNightLights(v: Map<*, *>): NightLights {
    val r = Record(v)
    val formerLevel = parseLevel(v["blueLight"])
    val former = NightLight(on = r.flag("nightLight", formerLevel > 0), level = formerLevel)
    val stored = v["nightLights"] as? Map<*, *> ?: emptyMap<String, Any?>()
    return NightLights(light = parseNightLight(stored["light"], former), dark = parseNightLight(stored["dark"], former))
}

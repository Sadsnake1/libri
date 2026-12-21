package libri.core

import libri.core.reader.DEFAULT_NIGHT_LIGHTS
import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.NightLight
import libri.core.reader.NightLights
import libri.core.reader.nightLightLevel
import libri.core.reader.nightLightOf
import libri.core.reader.nightLightOnPage
import libri.core.reader.nightLightShows
import libri.core.reader.parseNightLights
import libri.core.reader.parseSettings
import libri.core.reader.withHalf
import libri.core.reader.withNightLight
import libri.core.util.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** test/night-light.test.ts ("the night light's two sets"). */
class NightLightTest {
    private fun both(on: Boolean, level: Int) = NightLights(NightLight(on, level), NightLight(on, level))

    @Test fun keepsOneSetForLightColorsAndOneForDarkOnesEachOnItsOwn() {
        var lights = withNightLight(DEFAULT_NIGHT_LIGHTS, true, on = true, level = 60)
        assertEquals(NightLight(true, 60), nightLightOf(lights, true))
        assertEquals(NightLight(false, 0), nightLightOf(lights, false))
        lights = withNightLight(lights, false, on = true, level = 20)
        lights = withNightLight(lights, true, on = false)
        // Off keeps its strength; the other set is as it was.
        assertEquals(NightLight(false, 60), nightLightOf(lights, true))
        assertEquals(NightLight(true, 20), nightLightOf(lights, false))
        assertEquals(listOf(0, 20), listOf(nightLightLevel(nightLightOf(lights, true)), nightLightLevel(nightLightOf(lights, false))))
    }

    /** The light key kept its moon on the day page when only the night's set was on, and its sun on the night page. */
    @Test fun theLightKeyFollowsThePageThatIsPutOn() {
        val nightOnly = DEFAULT_SETTINGS.copy(nightLights = withNightLight(DEFAULT_NIGHT_LIGHTS, true, on = true, level = 40))
        assertEquals(listOf(true, false, true), listOf(true, false, true).map { night -> nightLightOnPage(withHalf(nightOnly, night)) })
        val dayOnly = DEFAULT_SETTINGS.copy(nightLights = withNightLight(DEFAULT_NIGHT_LIGHTS, false, on = true, level = 40))
        assertEquals(listOf(false, true, false), listOf(true, false, true).map { night -> nightLightOnPage(withHalf(dayOnly, night)) })
        // On at no strength warms nothing.
        assertEquals(false, nightLightShows(withNightLight(DEFAULT_NIGHT_LIGHTS, true, on = true, level = 0), true))
    }

    @Test fun putsTheOneSetThereWasBeforeIntoBoth() {
        assertEquals(both(true, 45), parseNightLights(mapOf("blueLight" to 45, "nightLight" to true)))
        // Its switch off: the strength kept, off in both.
        assertEquals(both(false, 45), parseNightLights(mapOf("blueLight" to 45, "nightLight" to false)))
        // From before the switch: on when it had a strength.
        assertEquals(both(true, 30), parseNightLights(mapOf("blueLight" to 30)))
        assertEquals(DEFAULT_NIGHT_LIGHTS, parseNightLights(emptyMap<String, Any?>()))
    }

    @Test fun readsTheTwoSetsBackAsStoredInStepsOf1BadValuesAsOff() {
        val stored = mapOf("light" to mapOf("on" to true, "level" to 22), "dark" to mapOf("on" to false, "level" to 900))
        assertEquals(
            NightLights(NightLight(true, 22), NightLight(false, 100)),
            parseNightLights(mapOf("nightLights" to stored, "blueLight" to 70, "nightLight" to true)),
        )
        assertEquals(DEFAULT_NIGHT_LIGHTS, parseNightLights(mapOf("nightLights" to mapOf("light" to "x"))))
        val settings = parseSettings(mapOf("blueLight" to 50, "nightLight" to true))
        assertEquals(both(true, 50), settings.nightLights)
        // Saved and read again, they stay apart.
        val apart = settings.copy(nightLights = withNightLight(settings.nightLights, false, on = false))
        assertEquals(apart.nightLights, parseSettings(Json.parse(Json.write(apart.toJson()))).nightLights)
    }
}

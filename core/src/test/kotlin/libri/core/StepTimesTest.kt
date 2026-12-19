package libri.core

import libri.core.util.StepAt
import libri.core.util.stepTimes
import org.junit.Assert.assertEquals
import org.junit.Test

/** An opening's or a start's steps as the report gives them. */
class StepTimesTest {
    private fun times(zero: Long, vararg at: Long) = stepTimes(zero, at.mapIndexed { i, t -> StepAt("s$i", t) }).map { it.sinceZero to it.sincePrevious }

    @Test fun eachStepCountsFromTheZeroAndFromTheStepBefore() {
        // zero, steps taken at, expected (since the zero, since the step before)
        val table = listOf(
            Triple(1000L, longArrayOf(1012, 1052, 1120), listOf(12L to 12L, 52L to 40L, 120L to 68L)),
            Triple(0L, longArrayOf(), emptyList()),
            // a step read a hair before the zero, on another thread's clock: no time, never negative
            Triple(500L, longArrayOf(498, 530), listOf(0L to 0L, 30L to 30L)),
            // a step read a hair before the one ahead of it: no time since it
            Triple(0L, longArrayOf(40, 39, 60), listOf(40L to 40L, 40L to 0L, 60L to 20L)),
            Triple(7L, longArrayOf(7), listOf(0L to 0L)),
        )
        for ((zero, at, want) in table) assertEquals("zero $zero", want, times(zero, *at))
    }

    @Test fun stepsKeepTheirNamesAndOrder() {
        val out = stepTimes(0, listOf(StepAt("file opened", 5), StepAt("package read", 9)))
        assertEquals(listOf("file opened", "package read"), out.map { it.name })
    }
}

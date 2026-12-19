package libri.core.util

/** One step of a timeline: its name and the clock's time it was taken at, in ms. */
class StepAt(val name: String, val at: Long)

/** A step's place in its timeline: the milliseconds since the timeline's zero and since the step before it. */
class StepTime(val name: String, val sinceZero: Long, val sincePrevious: Long)

/**
 * A timeline's numbers: each step, in the order taken, with the milliseconds since `zero` (a tap, the process's start)
 * and since the step before it. A step the clock puts before the zero or before the step ahead of it (two threads'
 * clocks read a hair apart) counts as no time, so no number is ever negative.
 */
fun stepTimes(zero: Long, steps: List<StepAt>): List<StepTime> {
    var last = zero
    return steps.map { s ->
        val at = maxOf(s.at, last)
        StepTime(s.name, at - zero, at - last).also { last = at }
    }
}

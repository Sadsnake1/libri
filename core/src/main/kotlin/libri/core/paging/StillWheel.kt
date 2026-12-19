package libri.core.paging

/**
 * How many rows a wheel (the font, the ink, the paper texture) turns when the finger lifts with E-ink on, where it does
 * not roll under the finger. A drag (the finger went past the slop) turns one row however far it went: one on when it
 * ended above where it began, one back when below, as the wheel would have rolled; none when it came back to its start.
 * A tap turns to the row it lands on: one back above the picked row (`pickedTop` to `pickedBottom`, in px from the
 * wheel's top), one on below it, none on it.
 */
fun stillWheelStep(dragged: Boolean, downY: Float, upY: Float, pickedTop: Float, pickedBottom: Float): Int = when {
    dragged -> when {
        upY < downY -> 1
        upY > downY -> -1
        else -> 0
    }
    upY < pickedTop -> -1
    upY > pickedBottom -> 1
    else -> 0
}

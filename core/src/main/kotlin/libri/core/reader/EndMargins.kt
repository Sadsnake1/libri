package libri.core.reader

/** The lines of text that always stay on a page, whatever the top and bottom margins say. */
private const val LEAST_LINES = 5

/** The room over and under the text in CSS px, and what both could still grow by. */
class EndMargins(val top: Double, val bottom: Double, val spare: Double)

/**
 * The top and bottom margins on a page with `height` CSS px between its bars. They are what the settings say while
 * [LEAST_LINES] lines of the reading size stay between them. With less left (large margins on a small screen, a phone
 * turned on its side, larger letters) both give way, each by its share of what it has over Libri's own margin; the
 * settings keep their numbers. Nothing under Libri's own margins gives way.
 */
fun endMargins(height: Double, s: AppSettings): EndMargins {
    val leastTop = minOf(s.marginTop, DEFAULT_SETTINGS.marginTop)
    val leastBottom = minOf(s.marginBottom, DEFAULT_SETTINGS.marginBottom)
    val over = s.marginTop - leastTop + s.marginBottom - leastBottom
    val room = maxOf(0.0, height - LEAST_LINES * s.fontSize * s.lineHeight - leastTop - leastBottom)
    if (over <= room) return EndMargins(s.marginTop, s.marginBottom, room - over)
    val share = room / over
    return EndMargins(leastTop + (s.marginTop - leastTop) * share, leastBottom + (s.marginBottom - leastBottom) * share, 0.0)
}

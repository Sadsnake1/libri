package libri.engine.util

/** A title or a name: runs of white space as one space, none at either end; `noBreak`: no-break spaces are white space too. */
internal fun oneLine(text: String, noBreak: Boolean = false): String {
    val out = StringBuilder(text.length)
    for (c in text) {
        if (c <= ' ' || (noBreak && c == '\u00A0')) { if (out.isNotEmpty() && out[out.length - 1] != ' ') out.append(' ') } else out.append(c)
    }
    if (out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
    return out.toString()
}

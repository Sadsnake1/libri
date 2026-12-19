package libri.engine.xml

import libri.engine.layout.Bidi

/**
 * What a parser notes of the chars it decodes, so that no later pass need read a whole chapter again: its no-break spaces
 * counted ([Dom.noBreaks]) and whether a right-to-left letter may be among them ([Dom.mayHoldRtl]). Only chars from
 * [FROM] on are handed in, so most of a Latin text costs one comparison a char.
 */
internal class Noted {
    private var noBreaks = 0
    private var mayHoldRtl = false

    fun clear() {
        noBreaks = 0
        mayHoldRtl = false
    }

    fun note(c: Char) {
        if (c.code == NO_BREAK) noBreaks++
        else if (!mayHoldRtl && c.code >= FIRST_RIGHT_TO_LEFT && Bidi.mayBeRtl(c)) mayHoldRtl = true
    }

    fun into(dom: Dom) {
        dom.noBreaks = noBreaks
        dom.mayHoldRtl = mayHoldRtl
    }

    companion object {
        /** The first char worth handing in: the no-break space. */
        const val FROM = 0xA0
        private const val NO_BREAK = 0xA0
        /** No right-to-left letter comes before Hebrew's block. */
        private const val FIRST_RIGHT_TO_LEFT = 0x0590
    }
}

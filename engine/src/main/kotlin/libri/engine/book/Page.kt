package libri.engine.book

import libri.engine.place.Place
import libri.engine.render.DisplayList

/** A page ready to draw, with what the screen shows around it. Never changed after it is handed over. */
class Page(
    @JvmField val chapter: Int,
    /** Its number within its chapter, from 0. */
    @JvmField val index: Int,
    /** How many pages its chapter has; -1 while that is not known (a first page shown before its chapter is laid out). */
    @JvmField val chapterPages: Int,
    @JvmField val list: DisplayList,
    /** Its first word: where the reader is. [Reader.cfiOf] turns it into the saved text. */
    @JvmField val place: Place,
    /** How far through the book its first word is, 0 to 1. */
    @JvmField val fraction: Double,
    /** Its number in the whole book, from 0, and the book's page count; -1 for both while the index is still being made. */
    @JvmField val number: Int,
    @JvmField val of: Int,
    /** Its links, four numbers per piece in the page's px: a tap away from all of them turns the page without asking the reading thread. */
    @JvmField val links: FloatArray = FloatArray(0),
    /** How far down its text and pictures go, in px from its top; -1 when not known. Scrolled text stacks pages by it. */
    @JvmField val bottom: Float = -1f,
    /** The contents entry it is in (an index into [Reader]'s `contents`): the last that starts on it or before; -1 for none. */
    @JvmField val entry: Int = -1,
    /** Whether [entry] begins on this page (a key back to a chapter's start goes to the one before from here). */
    @JvmField val entryOpens: Boolean = false,
    /** Where each of its rows starts, in px from its first row's top: scrolled text comes to rest on one. */
    @JvmField val rowTops: FloatArray = FloatArray(0),
    /** The first contents entry that starts on this page, or -1: a key back goes to the entry before it. */
    @JvmField val entryFirst: Int = -1,
    /** Where each row of [rowTops] ends (its line box's foot), in the same px. */
    @JvmField val rowBottoms: FloatArray = FloatArray(0),
    /** Whether a contents entry begins at the next page's top, in the same file: scrolled text ends a chapter here. */
    @JvmField val endsEntry: Boolean = false,
    /** Its file's own heading when no contents entry starts in that file ([entry] is then one of a file before); else "". */
    @JvmField val heading: String = "",
    /** Where the next page of its chapter begins: its words all stand before. Null at the chapter's end, or where that is not laid out. */
    @JvmField val end: Place? = null,
)

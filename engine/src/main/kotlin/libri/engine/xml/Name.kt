package libri.engine.xml

import libri.engine.util.Interner

/**
 * The names the engine knows by number: tags first, then attributes. A book's [Interner] is seeded with
 * these in this order, so `Name.BODY` is the same number in every book and a tag check is one comparison.
 * Names a book brings that are not here get the numbers after [COUNT].
 */
object Name {
    const val DOCUMENT = 0
    const val HTML = 1
    const val HEAD = 2
    const val BODY = 3
    const val TITLE = 4
    const val META = 5
    const val LINK = 6
    const val STYLE = 7
    const val SCRIPT = 8
    const val P = 9
    const val DIV = 10
    const val SPAN = 11
    const val A = 12
    const val I = 13
    const val EM = 14
    const val B = 15
    const val STRONG = 16
    const val BR = 17
    const val IMG = 18
    const val H1 = 19
    const val H2 = 20
    const val H3 = 21
    const val H4 = 22
    const val H5 = 23
    const val H6 = 24
    const val BLOCKQUOTE = 25
    const val UL = 26
    const val OL = 27
    const val LI = 28
    const val SECTION = 29
    const val ARTICLE = 30
    const val HEADER = 31
    const val FOOTER = 32
    const val NAV = 33
    const val ASIDE = 34
    const val FIGURE = 35
    const val FIGCAPTION = 36
    const val HR = 37
    const val PRE = 38
    const val TABLE = 39
    const val TBODY = 40
    const val THEAD = 41
    const val TFOOT = 42
    const val TR = 43
    const val TD = 44
    const val TH = 45
    const val DL = 46
    const val DT = 47
    const val DD = 48
    const val SUP = 49
    const val SUB = 50
    const val SMALL = 51
    const val CITE = 52
    const val CODE = 53
    const val SVG = 54
    const val IMAGE = 55
    const val TEMPLATE = 56
    const val ADDRESS = 57
    const val CENTER = 58
    const val FORM = 59
    const val MAIN = 60
    const val VAR = 61
    const val DFN = 62
    const val U = 63
    const val S = 64
    const val BIG = 65
    const val Q = 66
    const val ABBR = 67
    const val RUBY = 68
    const val RT = 69
    const val RP = 70
    const val CAPTION = 71
    const val COL = 72
    const val COLGROUP = 73
    const val AUDIO = 74
    const val VIDEO = 75
    const val SOURCE = 76
    const val OBJECT = 77
    const val IFRAME = 78
    const val MATH = 79
    const val CLASS = 80
    const val ID = 81
    const val HREF = 82
    const val SRC = 83
    const val REL = 84
    const val TYPE = 85
    const val LANG = 86
    const val DIR = 87
    const val ALT = 88
    const val WIDTH = 89
    const val HEIGHT = 90
    const val NAME = 91
    const val VALUE = 92
    const val START = 93
    const val MEDIA = 94
    const val CONTENT = 95
    const val CHARSET = 96
    const val COLSPAN = 97
    const val ROWSPAN = 98
    const val XML_LANG = 99
    const val EPUB_TYPE = 100
    const val XLINK_HREF = 101
    const val HTTP_EQUIV = 102
    const val FULL_PATH = 103
    const val IDREF = 104
    const val LINEAR = 105
    const val PROPERTIES = 106
    const val MEDIA_TYPE = 107
    /** Libri's own mark on a `<br>` the HTML parser made of a `</br>` closing the `<br>` just before it (HtmlParser). */
    const val CLOSES_BR = 108
    const val COUNT = 109

    private val ALL = arrayOf("#document", "html", "head", "body", "title", "meta", "link", "style", "script", "p", "div", "span", "a", "i", "em", "b", "strong", "br", "img", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "ul", "ol", "li", "section", "article", "header", "footer", "nav", "aside", "figure", "figcaption", "hr", "pre", "table", "tbody", "thead", "tfoot", "tr", "td", "th", "dl", "dt", "dd", "sup", "sub", "small", "cite", "code", "svg", "image", "template", "address", "center", "form", "main", "var", "dfn", "u", "s", "big", "q", "abbr", "ruby", "rt", "rp", "caption", "col", "colgroup", "audio", "video", "source", "object", "iframe", "math", "class", "id", "href", "src", "rel", "type", "lang", "dir", "alt", "width", "height", "name", "value", "start", "media", "content", "charset", "colspan", "rowspan", "xml:lang", "epub:type", "xlink:href", "http-equiv", "full-path", "idref", "linear", "properties", "media-type", "libri:closes-br")

    /** Whether `tag` is a picture's: `img`, SVG's `image`, or `svg`. */
    fun isPicture(tag: Int): Boolean = tag == IMG || tag == IMAGE || tag == SVG

    /** A fresh interner holding the known names at their fixed numbers. */
    fun interner(): Interner {
        val names = Interner(1024)
        for (n in ALL) names.intern(n)
        check(names.size == COUNT)
        return names
    }
}

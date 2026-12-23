package libri.engine.epub

import libri.engine.io.BookError
import libri.engine.io.Zip

/** Tells a copy-protected EPUB from one whose only "encryption" is scrambled fonts, before anything is shown. */
object Protection {
    /** Throws a [BookError] of kind Protected when the book cannot be read without a key. */
    fun check(zip: Zip) {
        // A rights.xml alone locks nothing: what is locked is named in encryption.xml.
        if (zip.find("META-INF/sinf.xml") != null || zip.find("META-INF/license.lcpl") != null) {
            throw BookError(BookError.Kind.Protected, "the book is copy-protected")
        }
        val encryption = zip.read("META-INF/encryption.xml") ?: return
        val text = String(encryption, Charsets.UTF_8)
        var at = text.indexOf("Algorithm=")
        while (at >= 0) {
            val quote = text[minOf(at + 10, text.length - 1)]
            val end = text.indexOf(quote, at + 11)
            val algorithm = if (end > at) text.substring(at + 11, end) else ""
            if (algorithm != "http://www.idpf.org/2008/embedding" && algorithm != "http://ns.adobe.com/pdf/enc#RC") {
                throw BookError(BookError.Kind.Protected, "the book is copy-protected")
            }
            at = text.indexOf("Algorithm=", at + 10)
        }
    }
}

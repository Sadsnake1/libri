package libri.engine.epub

import libri.engine.io.Decode
import libri.engine.io.Paths
import libri.engine.xml.Dom
import libri.engine.xml.Name
import libri.engine.xml.XmlParser
import java.security.MessageDigest

/**
 * Unscrambles fonts a book ships scrambled (`META-INF/encryption.xml`), from the two methods' public descriptions: a
 * fixed XOR over the file's first bytes, the IDPF's (1,040 bytes, key = SHA-1 of the unique identifier without white
 * space) and Adobe's (1,024 bytes, key = the identifier's UUID as 16 bytes).
 */
object FontKeys {
    const val IDPF = "idpf"
    const val ADOBE = "adobe"

    /** Which method scrambles each font, by its path in the book, read from encryption.xml: [IDPF] or [ADOBE]. */
    fun methods(encryptionXml: ByteArray): Map<String, String> {
        val names = Name.interner()
        val text = Decode.text(encryptionXml)
        val dom = XmlParser(names).parse(text.chars, text.length)
        // By their names without the prefix the file gives them (`enc:EncryptedData`).
        fun local(tag: Int): String = names.text(tag).substringAfter(':')
        val algorithm = names.intern("algorithm")
        val uri = names.intern("uri")
        val out = HashMap<String, String>()
        for (node in 1 until dom.size) {
            if (!dom.isElement(node) || local(dom.tag[node]) != "encrypteddata") continue
            var kind: String? = null
            var path: String? = null
            for (n in node + 1 until dom.size) {
                if (dom.parent[n] != node && !within(dom, n, node)) break
                if (!dom.isElement(n)) continue
                when (local(dom.tag[n])) {
                    "encryptionmethod" -> kind = when (dom.attrText(n, algorithm)?.trim()) {
                        "http://www.idpf.org/2008/embedding" -> IDPF
                        "http://ns.adobe.com/pdf/enc#RC" -> ADOBE
                        else -> null
                    }
                    "cipherreference" -> path = dom.attrText(n, uri)?.trim()?.let { Paths.clean(Paths.percentDecode(it)) }
                }
            }
            if (kind != null && path != null) out[path] = kind
        }
        return out
    }

    fun idpf(font: ByteArray, uniqueIdentifier: String): ByteArray {
        val id = uniqueIdentifier.filter { it != ' ' && it != '\t' && it != '\r' && it != '\n' }
        val key = MessageDigest.getInstance("SHA-1").digest(id.toByteArray(Charsets.UTF_8))
        return xor(font, key, 1040)
    }

    /** The 32 hex digits of an identifier that is a UUID, else null. */
    fun uuid(identifier: String): String? = identifier.trim().removePrefix("urn:uuid:").filter { it.isLetterOrDigit() }.takeIf { id -> id.length == 32 && id.all { Character.digit(it, 16) >= 0 } }

    fun adobe(font: ByteArray, identifier: String): ByteArray {
        val hex = uuid(identifier) ?: return font
        val key = ByteArray(16) { ((Character.digit(hex[it * 2], 16) shl 4) or Character.digit(hex[it * 2 + 1], 16)).toByte() }
        return xor(font, key, 1024)
    }

    private fun xor(font: ByteArray, key: ByteArray, count: Int): ByteArray {
        val out = font.copyOf()
        for (i in 0 until minOf(count, out.size)) out[i] = (out[i].toInt() xor key[i % key.size].toInt()).toByte()
        return out
    }

    private fun within(dom: Dom, node: Int, ancestor: Int): Boolean {
        var n = node
        while (n > ancestor) n = dom.parent[n]
        return n == ancestor
    }
}

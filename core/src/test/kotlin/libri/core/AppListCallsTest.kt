package libri.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The app's guard against calls Android 13 and 14 do not have, as `engine` and `core` have theirs (`-Xjdk-release=17`).
 * Java 21 gave `List` removeFirst, removeLast, addFirst, addLast, getFirst and getLast, and Android has them from 15: a
 * list's `removeLast()` compiles to Java's and ends Libri on 13 and 14 only. So in `app` they are called only on a value
 * made or declared as an `ArrayDeque` (Kotlin's has them all, and Java's since long before 13), and `Math.clamp` not at
 * all (`coerceIn` does it). Read as text, as [PackageRuleTest] reads the app; a name in a comment is no call.
 */
class AppListCallsTest {
    private val root: File = listOf(File("."), File("..")).first { File(it, "app/src/main").isDirectory }

    /** A call of one of the six, with what stands before its dot (a name, or the end of an expression). */
    private val call = Regex("""(\w+|\))?(\s*\})?\s*\.(removeFirst|removeLast|getFirst|getLast)\(\)|(\w+|\))?(\s*\})?\s*\.(addFirst|addLast)\(""")
    private val clamp = Regex("""\bMath\.clamp\(""")

    @Test fun androidFifteensListCallsAreOnlyMadeOnADeque() {
        val wrong = ArrayList<String>()
        File(root, "app/src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val path = f.relativeTo(root).invariantSeparatorsPath
            val text = withoutComments(f.readText())
            for (m in clamp.findAll(text)) wrong += "$path: Math.clamp"
            for (m in call.findAll(text)) {
                val name = m.groupValues[1].ifEmpty { m.groupValues[4] }
                val closed = m.groupValues[2].isNotEmpty() || m.groupValues[5].isNotEmpty()
                val before = text.substring(maxOf(0, m.range.first - 40), m.range.first + m.value.indexOf('.'))
                val deque = if (closed) before.trimEnd().endsWith("ArrayDeque() }") || before.contains("ArrayDeque()")
                    else Regex("""\b(?:val|var)\s+${Regex.escape(name)}\b[^\n]*ArrayDeque""").containsMatchIn(text)
                if (!deque) wrong += "$path: ${m.value.trim()}"
            }
        }
        assertEquals("a call Android 13 and 14 do not have, on what is not an ArrayDeque", emptyList<String>(), wrong)
    }
}

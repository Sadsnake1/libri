package libri.engine

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every name the app's ink sets on a shader is declared in that shader: a wrong uniform name fails only on a phone, the
 * first time that ink is used. Read as text from the app's sources, as no app test runs here.
 */
class ShaderNamesTest {
    /** A source file of the app, from the repository's `native` folder or from a module's own (Gradle runs tests there). */
    private fun source(path: String): String = listOf(File(path), File("../$path")).first { it.isFile }.readText()

    /** A shader's text in Shaders.kt: `const val NAME = NOISE + """…"""`, the shared noise's text with it. */
    private fun shader(all: String, name: String): String {
        fun block(start: String): String {
            val from = all.indexOf(start).also { assertTrue("no $start in Shaders.kt", it >= 0) }
            val open = all.indexOf("\"\"\"", from) + 3
            return all.substring(open, all.indexOf("\"\"\"", open))
        }
        return block("const val NOISE") + block("const val $name =")
    }

    /** A function's body in InkLayer.kt: from its head to its closing brace at the companion's indent. */
    private fun body(all: String, head: String): String {
        val from = all.indexOf(head).also { assertTrue("no $head in InkLayer.kt", it >= 0) }
        return all.substring(from, all.indexOf("\n        }\n", from))
    }

    private val set = Regex("""set(?:Float|Color|Int)Uniform\("(\w+)"|setInputShader\("(\w+)"""")

    private fun names(code: String): Set<String> = set.findAll(code).map { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }.toSet()

    private fun declared(shader: String, name: String): Boolean = Regex("""uniform\s+\w+\s+$name\s*(\[\d+])?;""").containsMatchIn(shader)

    @Test fun everyNameTheInkSetsIsDeclaredInItsShader() {
        val layer = source("app/src/main/kotlin/libri/app/ink/InkLayer.kt")
        val shaders = source("app/src/main/kotlin/libri/app/ink/Shaders.kt")
        val ink = shader(shaders, "INK")
        val lab = shader(shaders, "LAB")
        val checks = listOf(
            "the old inks" to (names(body(layer, "private fun configure(")) to ink),
            "the lab inks" to (names(body(layer, "private fun configureLab(")) to lab),
            // draw() sets these on either shader.
            "the old inks, in draw" to (names(body(layer, "fun draw(")) to ink),
            "the lab inks, in draw" to (names(body(layer, "fun draw(")) to lab),
        )
        for ((who, pair) in checks) {
            val (set, shader) = pair
            assertTrue("$who set no names", set.isNotEmpty())
            for (name in set) assertTrue("$who set \"$name\", which the shader does not declare", declared(shader, name))
        }
    }
}

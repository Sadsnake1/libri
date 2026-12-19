package libri.core

import libri.core.library.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream

/**
 * Code nothing calls, found on the compiled classes of the engine, core and the desk tool, where a name shared by two
 * classes or a common word cannot hide it (UnusedCodeTest reads the sources). A method or a property is used when some
 * other method names it in its code: in its own class, in a class or interface above it, or in one below it. It is used
 * too when a class or interface outside ours declares it (the platform calls it), or when the app's sources name it as
 * text (the app is not compiled here). A use in a test does not count. Inline functions and const values leave no call
 * and are left out, and so is what Kotlin writes by itself (a data class's copy and components, an enum's values). A
 * method that only calls itself is unused; two that only call each other are not caught.
 */
class UnusedMembersTest {
    /** The repository's `native` folder: the working folder under tools/kc.sh, the parent of a module's under Gradle. */
    private val root: File = listOf(File("."), File("..")).first { File(it, "app/src/main").isDirectory }

    /** Unused and kept, each for its reason. */
    private val kept = setOf(
        // Cascaded for the layout, which does not use it yet (docs/ENGINE.md).
        "libri.engine.css.Style.breakInside",
        // The page size and type setting an index was made for. Nothing reads it; taking it out changes how Reader makes
        // and reads its index.
        "libri.engine.cache.PageIndex.specKey",
        // What a PDF read so far keeps, the bounds PdfMemoryTest holds it to.
        "libri.engine.pages.PdfScans.objectsKept",
        "libri.engine.pages.PdfScans.streamsKept",
    )

    @Test fun everyMethodAndPropertyIsUsed() {
        val here = File(Library::class.java.protectionDomain.codeSource.location.toURI())
        // tools/kc.sh compiles the three modules into one folder, this test's own; Gradle gives each its own, and builds
        // the desk tool only when asked: a module whose classes are missing or older than its sources is read as text.
        val modules = listOf("engine", "core", "desk")
        val (folders, asText) = if (File(here, "libri/desk").isDirectory) listOf(here) to emptyList()
        else modules.partition { fresh(it) }.let { (built, stale) -> built.map { classesOf(it) } to stale }
        assertTrue("the engine's and core's classes are built", "engine" !in asText && "core" !in asText)

        val uses = ArrayList<Use>()
        val classes = folders.flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "class" }.map { read(it, uses) }.toList() }
        val ours = classes.associateBy { it.name }
        val usesOf = uses.groupBy { it.key }
        val below = HashMap<String, MutableList<String>>()
        for (c in classes) for (s in c.supers) below.getOrPut(s) { ArrayList() } += c.name
        val inApp = (listOf("app") + asText).flatMap { words(sourcesOf(it)) }.toHashSet()
        val inline = modules.flatMap { m -> sourcesOf(m).flatMap { t -> INLINE.findAll(t).map { it.groupValues[1] } } }.toHashSet()
        val outside = HashMap<String, Set<String>?>()

        /** The class, every class and interface above it, and every one of ours below it: where a use of its member may name it. */
        fun family(name: String): Set<String> {
            val seen = HashSet<String>()
            val up = ArrayDeque(listOf(name))
            while (up.isNotEmpty()) up.removeLast().let { if (seen.add(it)) ours[it]?.supers?.let(up::addAll) }
            val down = ArrayDeque(listOf(name))
            while (down.isNotEmpty()) for (k in below[down.removeLast()].orEmpty()) if (seen.add(k)) down += k
            return seen
        }
        fun declaredOutside(family: Set<String>, method: String) = (family.filter { it !in ours } + "java/lang/Object").any { c ->
            val names = if (c in outside) outside[c] else methodNames(c).also { outside[c] = it }
            names == null || method in names
        }
        /** Read or called by the family, from a method not in `own` ("class#key"). */
        fun usedBy(key: String, family: Set<String>, own: Set<String>) =
            usesOf[key].orEmpty().any { it.read && it.owner in family && (it.inMethod == null || "${it.inClass}#${it.inMethod}" !in own) }

        val unused = ArrayList<String>()
        for (c in classes) {
            if (SKIPPED_CLASS.containsMatchIn(c.name.substringAfterLast('/'))) continue
            val family = family(c.name)
            val shown = c.name.replace('/', '.')
            val (properties, methods) = membersOf(c)
            for (m in methods) {
                val name = plain(m)
                // The method Kotlin writes for a call that leaves out arguments with defaults stands for this one.
                val defaults = c.methods.filter { it.name == m.name + "\$default" }.map { it.key }
                val own = (defaults + m.key).map { "${c.name}#$it" }.toSet()
                val isUsed = usedBy(m.key, family, own) || defaults.any { usedBy(it, family, own) } ||
                    declaredOutside(family, m.name) || name in inApp || name in inline
                if (!isUsed) unused += "$shown.$name"
            }
            // A companion's property keeps its field in the class around it, and is looked at with the companion.
            val outer = if (c.name.endsWith("\$Companion")) ours[c.name.removeSuffix("\$Companion")] else null
            if (outer != null) {
                val fields = membersOf(outer).first.values.filter { it.field != null && it.getters.isEmpty() && it.setters.isEmpty() }
                for (p in properties.values) if (p.field == null) fields.firstOrNull { it.field!!.name in p.names }?.let { p.field = it.field; p.fieldIn = outer }
            }
            val ofCompanion = ours[c.name + "\$Companion"]?.let { k -> membersOf(k).first.values.filter { it.field == null }.flatMap { it.names } }.orEmpty().toSet()
            for ((name, p) in properties) {
                val field = p.field
                if (field != null && p.getters.isEmpty() && p.setters.isEmpty() && p.fieldIn == null && name in ofCompanion) continue
                val at = p.fieldIn ?: c
                val atFamily = if (at === c) family else family(at.name)
                // Its own methods, whose uses are not uses: its accessors, and those Kotlin writes so another class reads
                // its field (access$get…).
                val own = (p.getters + p.setters).map { "${c.name}#${it.key}" }.toHashSet()
                val access = if (field == null) emptyList() else usesOf[field.key].orEmpty()
                    .filter { it.read && it.inClass == at.name && it.inMethod?.startsWith("access$") == true }.mapNotNull { it.inMethod }.distinct()
                for (a in access) own += "${at.name}#$a"
                val isUsed = p.getters.any { usedBy(it.key, family, own) } ||
                    (field != null && usedBy(field.key, atFamily, own)) ||
                    access.any { usedBy(it, atFamily, own) } ||
                    (p.getters + p.setters).any { declaredOutside(family, it.name) } ||
                    p.names.any { it in inApp || it in inline }
                if (!isUsed) unused += "$shown.$name"
            }
        }
        assertEquals("never used but in a test", emptyList<String>(), unused.filter { it !in kept }.sorted())
        assertEquals("kept as unused but used", emptyList<String>(), kept.filter { it !in unused })
    }

    /** A class's properties, by name, and its other methods, without what Kotlin writes by itself. */
    private fun membersOf(c: ClassFile): Pair<Map<String, Property>, List<Member>> {
        val properties = LinkedHashMap<String, Property>()
        val methods = ArrayList<Member>()
        for (f in c.fields) {
            if (f.access and SYNTHETIC != 0 || f.constant || '$' in f.name || f.name == "INSTANCE" || f.name == "Companion") continue
            properties.getOrPut(f.name) { Property() }.apply { field = f; names += f.name }
        }
        for (m in c.methods) {
            if (m.access and (SYNTHETIC or BRIDGE) != 0) continue
            val plain = plain(m)
            if ('$' in plain || '-' in plain || WRITTEN_BY_KOTLIN.matches(plain)) continue
            val accessor = ACCESSOR.matchEntire(plain)
            val kind = accessor?.groupValues?.get(1)
            val getter = kind != null && kind != "set" && m.desc.startsWith("()") && m.desc != "()V"
            val setter = kind == "set" && m.desc.endsWith(")V") && ONE_PARAMETER.matches(m.desc)
            if (!getter && !setter) {
                methods += m
                continue
            }
            val rest = accessor!!.groupValues[2]
            // `getURL` is the getter of URL, `getUrl` of url.
            val lower = rest.replaceFirstChar { it.lowercase() }
            val names = if (kind == "is") listOf(plain) else if (rest.length > 1 && rest[1].isUpperCase()) listOf(rest, lower, "is$rest") else listOf(lower, rest, "is$rest")
            properties.getOrPut(names.firstOrNull { it in properties } ?: names[0]) { Property() }.apply {
                if (getter) getters += m else setters += m
                this.names += names
            }
        }
        return properties to methods
    }

    /** A member's name without the module's name Kotlin puts after an internal one's. */
    private fun plain(m: Member) = m.name.replace(INTERNAL, "")

    private fun classesOf(module: String) = File(root, "$module/build/classes/kotlin/main")

    private fun newest(dir: File, extension: String): Long =
        dir.walkTopDown().filter { it.isFile && it.extension == extension }.maxOfOrNull { it.lastModified() } ?: -1L

    /** Whether Gradle built a module's classes since its sources last changed. */
    private fun fresh(module: String): Boolean = newest(classesOf(module), "class").let { it >= 0 && it >= newest(File(root, "$module/src/main"), "kt") }

    /** A module's main sources, each without its comments. */
    private fun sourcesOf(module: String): List<String> =
        File(root, "$module/src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }.map { withoutComments(it.readText()) }.toList()

    private fun words(texts: List<String>): List<String> = texts.flatMap { t -> WORD.findAll(t).map { it.value }.toList() }

    /** The names of every method a class outside ours and those above it declare, or null when it cannot be loaded. */
    private fun methodNames(name: String): Set<String>? = try {
        val names = HashSet<String>()
        val todo = ArrayDeque<Class<*>>(listOf(Class.forName(name.replace('/', '.'), false, javaClass.classLoader)))
        while (todo.isNotEmpty()) {
            val k = todo.removeLast()
            for (m in k.declaredMethods) names += m.name
            k.superclass?.let { todo += it }
            todo.addAll(k.interfaces)
        }
        names
    } catch (_: Throwable) {
        null
    }

    /** A field or method as its class file declares it; `constant` for a const value, whose uses are copies of it. */
    private class Member(val name: String, val desc: String, val access: Int, val constant: Boolean) {
        val key = "$name $desc"
    }

    /** What a class file declares: its name, the classes and interfaces right above it (not Object), its fields and methods. */
    private class ClassFile(val name: String, val supers: List<String>, val fields: List<Member>, val methods: List<Member>)

    /**
     * A field or method a class names: its owner and key, whether it is read or called (not written), and the method whose
     * code names it (null for a method handle, whose user is not known).
     */
    private class Use(val owner: String, val key: String, val read: Boolean, val inClass: String, val inMethod: String?)

    /**
     * A property by its name: its field (in `fieldIn` when that is not the property's class: a companion's), its getters
     * and setters, and the names it may go by in the sources.
     */
    private class Property {
        var field: Member? = null
        var fieldIn: ClassFile? = null
        val getters = ArrayList<Member>()
        val setters = ArrayList<Member>()
        val names = HashSet<String>()
    }

    /** Reads a class file (JVM specification, chapter 4), adding to `uses` what its code names. */
    private fun read(file: File, uses: MutableList<Use>): ClassFile = DataInputStream(BufferedInputStream(FileInputStream(file))).use { d ->
        check(d.readInt() == 0xCAFEBABE.toInt()) { "$file is not a class file" }
        d.readInt() // its version
        // The constant pool: what each entry is, the one or two entries it points at, and its text.
        val count = d.readUnsignedShort()
        val tags = IntArray(count)
        val first = IntArray(count)
        val second = IntArray(count)
        val text = arrayOfNulls<String>(count)
        var i = 1
        while (i < count) {
            val tag = d.readUnsignedByte()
            tags[i] = tag
            when (tag) {
                1 -> text[i] = d.readUTF()
                3, 4 -> d.readInt()
                5, 6 -> { d.readLong(); i++ } // a long or double takes two entries
                7, 8, 16, 19, 20 -> first[i] = d.readUnsignedShort()
                15 -> { first[i] = d.readUnsignedByte(); second[i] = d.readUnsignedShort() }
                9, 10, 11, 12, 17, 18 -> { first[i] = d.readUnsignedShort(); second[i] = d.readUnsignedShort() }
                else -> error("$file: a constant of kind $tag")
            }
            i++
        }
        fun utf(index: Int) = text[index]!!
        fun className(index: Int) = utf(first[index])
        d.readUnsignedShort() // its access
        val name = className(d.readUnsignedShort())
        val supers = ArrayList<String>()
        d.readUnsignedShort().let { if (it != 0 && className(it) != "java/lang/Object") supers += className(it) }
        repeat(d.readUnsignedShort()) { supers += className(d.readUnsignedShort()) }
        /** The field or method reference at `index`, as a use. */
        fun use(index: Int, read: Boolean, inMethod: String?) {
            val nameAndType = second[index]
            uses += Use(className(first[index]), utf(first[nameAndType]) + " " + utf(second[nameAndType]), read, name, inMethod)
        }
        fun members(methods: Boolean): List<Member> = List(d.readUnsignedShort()) {
            val access = d.readUnsignedShort()
            val memberName = utf(d.readUnsignedShort())
            val desc = utf(d.readUnsignedShort())
            var constant = false
            repeat(d.readUnsignedShort()) {
                val attribute = utf(d.readUnsignedShort())
                val body = ByteArray(d.readInt()).also { d.readFully(it) }
                if (attribute == "ConstantValue") constant = true
                if (attribute == "Code" && methods) instructions(file, body) { op, index -> use(index, op != PUTFIELD && op != PUTSTATIC, "$memberName $desc") }
            }
            Member(memberName, desc, access, constant)
        }
        val fields = members(methods = false)
        val methods = members(methods = true)
        // A method handle (a lambda's body, a function passed by reference) names its member for a user not known here.
        for (k in 1 until count) if (tags[k] == 15) use(second[k], first[k] !in 3..4, null)
        ClassFile(name, supers, fields, methods)
    }

    /** Calls `each` with the opcode and the constant's index of every field access and method call in a Code attribute. */
    private fun instructions(file: File, code: ByteArray, each: (Int, Int) -> Unit) {
        fun u1(at: Int) = code[at].toInt() and 0xFF
        fun u2(at: Int) = u1(at) shl 8 or u1(at + 1)
        fun s4(at: Int) = u2(at) shl 16 or u2(at + 2)
        val start = 8 // after the stack's and locals' sizes and the code's length
        val end = start + s4(4)
        var p = start
        while (p < end) {
            val op = u1(p)
            val table = p + 1 + 3 - (p - start) % 4 // a switch's table, at the next multiple of four
            p += when (op) {
                in GETSTATIC..INVOKEINTERFACE -> { each(op, u2(p + 1)); if (op == INVOKEINTERFACE) 5 else 3 }
                0xAA -> table - p + 12 + (s4(table + 8) - s4(table + 4) + 1) * 4 // tableswitch
                0xAB -> table - p + 8 + s4(table + 4) * 8 // lookupswitch
                0xC4 -> if (u1(p + 1) == 0x84) 6 else 4 // wide, of an iinc or a load or store
                0x10, 0x12, in 0x15..0x19, in 0x36..0x3A, 0xA9, 0xBC -> 2
                0x11, 0x13, 0x14, 0x84, in 0x99..0xA8, 0xBB, 0xBD, 0xC0, 0xC1, 0xC6, 0xC7 -> 3
                0xC5 -> 4
                0xBA, 0xC8, 0xC9 -> 5
                in 0x00..0xC3 -> 1
                else -> error("$file: opcode $op")
            }
        }
        check(p == end) { "$file: code read past its end" }
    }
}

private const val SYNTHETIC = 0x1000
private const val BRIDGE = 0x0040
private const val GETSTATIC = 0xB2
private const val PUTSTATIC = 0xB3
private const val PUTFIELD = 0xB5
private const val INVOKEINTERFACE = 0xB9

private val WORD = Regex("""\b[A-Za-z_]\w*\b""")

/** Classes Kotlin makes by itself: lambdas and objects without a name, inlined copies, `when` tables, interfaces' bodies. */
private val SKIPPED_CLASS = Regex("""[$]\d|[$][$]|[$](?:sam|inlined|WhenMappings|DefaultImpls)""")

/** Methods Kotlin writes by itself, and the entry points. */
private val WRITTEN_BY_KOTLIN = Regex("""<init>|<clinit>|main|component\d+|copy|equals|hashCode|toString|values|valueOf|getEntries|readResolve""")

/** The module's name Kotlin puts after an internal member's. */
private val INTERNAL = Regex("""[$](?:main|engine|core|desk)$""")

private val ACCESSOR = Regex("""(get|is|set)([A-Z].*)""")
private val ONE_PARAMETER = Regex("""\(\[*(?:[ZBCSIJFD]|L[^;]+;)\).*""")
private val INLINE = Regex("""\binline\s+(?:fun|val|var)\s+(?:<[^>]*>\s*)?(?:[\w.<>?]+\.)?(\w+)""")

package libri.engine.css

/**
 * What a sheet's parser dropped, counted by name, when it is given one ([CssParser.tally]; `desk sweep` gives one, the
 * reader never does): declarations of a property the engine does not know, declarations whose value it could not read,
 * and selectors it never matches or could not read, by the pseudo-class, pseudo-element or at-rule that dropped them.
 */
class CssTally {
    @JvmField val unknown = HashMap<String, Int>()
    @JvmField val unread = HashMap<String, Int>()
    @JvmField val selectors = HashMap<String, Int>()

    /** A declaration of property `name`, which the engine does not know. */
    internal fun unknownProperty(name: String) = add(unknown, name)

    /** A declaration of property `name` whose value could not be read. */
    internal fun unreadValue(name: String) = add(unread, name)

    /** An at-rule dropped whole, by its name. */
    internal fun droppedRule(name: String) = add(selectors, name)

    private fun add(into: HashMap<String, Int>, name: String) {
        into[name] = (into[name] ?: 0) + 1
    }

    /** Selector `text`, parsed as `parsed` (null: not read): tallied when dropped, by each pseudo-class it holds that is not read. */
    internal fun selector(text: String, parsed: Selector?) {
        if (parsed == null) { add(selectors, NOT_READ); return }
        if (parsed.parts.none { it.never }) return
        var named = false
        for (m in PSEUDO.findAll(text)) {
            val name = m.value.lowercase()
            if (name.removePrefix(":") in READ) continue
            add(selectors, name)
            named = true
        }
        if (!named) add(selectors, NOT_READ)
    }

    private companion object {
        const val NOT_READ = "(not read)"
        val PSEUDO = Regex("::?[A-Za-z][A-Za-z0-9-]*")
        /** The pseudo-classes [Selector.parse] reads. */
        val READ = setOf("first-child", "last-child", "first-of-type", "last-of-type", "link", "any-link", "not", "nth-child")
    }
}

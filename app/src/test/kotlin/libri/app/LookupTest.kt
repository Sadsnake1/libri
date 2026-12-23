package libri.app

import libri.app.kit.Strings
import libri.app.shared.Lookup
import libri.app.shell.Threads
import libri.core.dict.DEXONLINE_NAME
import libri.core.dict.FetchLike
import libri.core.dict.FetchResult
import libri.core.dict.ROMANIAN_WIKTIONARY_NAME
import libri.core.dict.WIKTIONARY_NAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The dictionary's lookup chain (shared/Lookup), on made-up pages: which dictionary is asked for which book and setting,
 * plainer forms, English and any language as the last tries, a form given its word's sound, what is kept in memory,
 * the twelve asks one look-up may make, and what the card says when the dictionary cannot be reached or refuses.
 */
class LookupTest {
    /** The network: canned answers by URL, 404 for the rest, every ask that reached it written down. */
    private class Net : FetchLike {
        val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
        val answers = ConcurrentHashMap<String, FetchResult>()
        /** When set, every ask fails so (the phone offline). */
        @Volatile var down: IOException? = null
        /** When set, every ask is answered with this status. */
        @Volatile var status: Int? = null
        @Volatile var before: (String) -> Unit = {}

        override fun get(url: String, headers: Map<String, String>, timeoutMs: Long): FetchResult {
            asked += url
            before(url)
            down?.let { throw it }
            status?.let { return FetchResult(it, "") }
            return answers[url] ?: FetchResult(404, "")
        }

        fun page(word: String, html: String, wiki: String = "en") { answers[pageUrl(word, wiki)] = FetchResult(200, html) }
        fun short(word: String, json: String) { answers[shortUrl(word)] = FetchResult(200, json) }
        fun dex(word: String, json: String) { answers["https://dexonline.ro/definitie/$word/json"] = FetchResult(200, json) }
    }

    /** Runs each task on a thread of its own, and keeps the threads, so a test can wait for one. */
    /** Runs each network task on a thread of its own, kept so a test can wait for one to end. */
    private class Spawner : AbstractExecutorService() {
        val started = CopyOnWriteArrayList<Thread>()
        override fun execute(command: Runnable) { Thread(command).also { it.isDaemon = true; started += it }.start() }
        override fun shutdown() {}
        override fun shutdownNow(): MutableList<Runnable> = ArrayList()
        override fun isShutdown(): Boolean = false
        override fun isTerminated(): Boolean = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
    }

    private val net = Net()
    private val spawner = Spawner()
    private var definitionsIn = "auto"

    /** The app's Threads, its network tasks on [spawner]; a task sent to the main thread fails, so `better` is never told here. */
    private val threads = Threads(spawner)

    private val lookup = Lookup(threads, net) { definitionsIn }

    /** One look-up, as [Lookup.look] runs it on its network thread; a Lookup none has left is at run 0. */
    private fun look(word: String, language: String?): Lookup.Result = lookup.answer(Lookup.Ask(0), word, language) {}

    private fun found(r: Lookup.Result): Lookup.Result.Found {
        assertTrue("not found: ${(r as? Lookup.Result.NotFound)?.note}; asked ${net.asked}", r is Lookup.Result.Found)
        return r as Lookup.Result.Found
    }

    private fun notFound(r: Lookup.Result): Lookup.Result.NotFound {
        assertTrue("found ${(r as? Lookup.Result.Found)?.markup}", r is Lookup.Result.NotFound)
        return r as Lookup.Result.NotFound
    }

    @Test fun anEnglishWordComesFromEnglishWiktionarysPageWithItsSound() {
        net.page("lantern", page("English", "A case that holds a small flame.", ipa = "/ˈlæn.tən/"))
        val r = found(look("Lantern,", "en-US"))
        assertEquals("Lantern", r.query)
        assertEquals(WIKTIONARY_NAME, r.source)
        assertEquals("/ˈlæn.tən/", r.phonetic)
        assertTrue(r.markup, r.markup.contains("A case that holds a small flame."))
    }

    @Test fun theShortDefinitionsAnswerWhenThePageHasNoEntry() {
        net.short("lantern", shortJson("en", "A lamp with a case."))
        val r = found(look("lantern", "en"))
        assertEquals("", r.phonetic)
        assertTrue(r.markup, r.markup.contains("A lamp with a case."))
    }

    @Test fun thePageIsTakenWhenItComesBeforeTheShortDefinitions() {
        net.page("lantern", page("English", "From the page."))
        net.short("lantern", shortJson("en", "From the short definitions."))
        // The short definitions wait for the page's thread to end.
        net.before = { url -> if (url == shortUrl("lantern")) spawner.started.last().join(5000) }
        val r = found(look("lantern", "en"))
        assertTrue(r.markup, r.markup.contains("From the page."))
    }

    @Test fun aPageThatComesAfterTheShortDefinitionsIsKeptForTheNextLookUp() {
        net.page("lantern", page("English", "From the page."))
        net.short("lantern", shortJson("en", "From the short definitions."))
        val pageLate = CountDownLatch(1)
        net.before = { url -> if (url == pageUrl("lantern")) pageLate.await(5, TimeUnit.SECONDS) }
        assertTrue(found(look("lantern", "en")).markup.contains("From the short definitions."))
        pageLate.countDown()
        spawner.started.last().join(5000)
        val asked = net.asked.size
        val again = found(look("lantern", "en"))
        assertTrue(again.markup, again.markup.contains("From the page."))
        assertEquals("asked again", asked, net.asked.size)
    }

    @Test fun aWordWithNoEntryIsFoundAsAPlainerForm() {
        net.page("glaive", page("English", "A blade on a pole."))
        val r = found(look("Glaives", "en"))
        assertEquals("glaive", r.query)
    }

    @Test fun aWordWithNoEntryIsTriedAsThreePlainerFormsAtMost() {
        // Glaives: glaives, glaive, glaif, and glaife, the fourth, never asked.
        notFound(look("Glaives", "en"))
        assertTrue(net.asked.any { it.contains("/glaif?") })
        assertFalse(net.asked.toString(), net.asked.any { it.contains("glaife") })
    }

    @Test fun aFormWithNoSoundOfItsOwnTakesTheSoundOfItsWord() {
        val plural = "<span class=\"form-of-definition\">plural of <span class=\"form-of-definition-link\">" +
            "<a href=\"./lantern#English\">lantern</a></span></span>"
        net.page("lanterns", page("English", plural))
        net.page("lantern", page("English", "A case that holds a small flame.", ipa = "/ˈlæn.tən/"))
        val r = found(look("lanterns", "en"))
        assertEquals("lanterns", r.query)
        assertEquals("lantern /ˈlæn.tən/", r.phonetic)
    }

    @Test fun aRomanianWordIsExplainedByDexonlineFirst() {
        net.dex("casa", """{"definitions":[{"htmlRep":"Clădire în care se locuiește.","sourceName":"DEX"}]}""")
        net.page("casa", page("română", "Locuință.", part = "Substantiv"), wiki = "ro")
        val r = found(look("casa", "ro"))
        assertEquals(DEXONLINE_NAME, r.source)
        assertTrue(r.markup, r.markup.contains("Clădire în care se locuiește."))
        assertEquals(listOf("https://dexonline.ro/definitie/casa/json"), net.asked)
    }

    @Test fun thenByRomanianWiktionaryThenByEnglishWiktionarysRomanianSection() {
        net.page("casa", page("română", "Locuință.", part = "Substantiv"), wiki = "ro")
        net.page("casa", page("Romanian", "A house."))
        assertEquals(ROMANIAN_WIKTIONARY_NAME, found(look("casa", "ro")).source)
        val second = Lookup(threads, net) { "auto" }
        net.answers.remove(pageUrl("casa", "ro"))
        val r = found(second.answer(Lookup.Ask(0), "casa", "ro") {})
        assertEquals(WIKTIONARY_NAME, r.source)
        assertTrue(r.markup, r.markup.contains("A house."))
    }

    @Test fun aWordOfAnotherLanguageIsExplainedByItsOwnWiktionaryThenByEnglishWiktionarysSection() {
        net.page("lanterne", page("Français", "Boîte où brûle une petite flamme.", part = "Nom commun"), wiki = "fr")
        net.page("lanterne", page("French", "A lantern."))
        val r = found(look("lanterne", "fr-CA"))
        assertEquals("Wiktionnaire (CC BY-SA)", r.source)
        assertTrue(r.markup, r.markup.contains("petite flamme"))
        val second = Lookup(threads, net) { "auto" }
        net.answers.remove(pageUrl("lanterne", "fr"))
        assertTrue(found(second.answer(Lookup.Ask(0), "lanterne", "fr") {}).markup.contains("A lantern."))
    }

    @Test fun definitionsAskedInEnglishComeFromEnglishWiktionaryAlone() {
        definitionsIn = "en"
        net.page("lanterne", page("Français", "Boîte où brûle une petite flamme.", part = "Nom commun"), wiki = "fr")
        net.page("lanterne", page("French", "A lantern."))
        assertTrue(found(look("lanterne", "fr")).markup.contains("A lantern."))
        assertFalse(net.asked.toString(), net.asked.any { it.startsWith("https://fr.") })
    }

    @Test fun aWordNotInTheBooksLanguageIsTriedAsEnglish() {
        net.page("weekend", page("English", "The days off at the end of a week."))
        val r = found(look("weekend", "fr"))
        assertTrue(r.markup, r.markup.contains("The days off"))
        assertTrue(net.asked.contains(pageUrl("weekend", "fr")))
    }

    @Test fun aWordInNoOtherLanguageIsFoundInWhicheverLanguageWiktionaryHasIt() {
        net.short("honig", shortJson("de", "A sweet food made by bees."))
        val r = found(look("Honig", "en"))
        assertEquals(WIKTIONARY_NAME, r.source)
        assertTrue(r.markup, r.markup.startsWith("<p><i>German</i></p>"))
        assertTrue(r.markup, r.markup.contains("A sweet food made by bees."))
    }

    @Test fun aWordLookedUpAgainOpensFromMemoryUnlessTheSettingChanged() {
        net.page("lanterne", page("Français", "Boîte où brûle une petite flamme.", part = "Nom commun"), wiki = "fr")
        net.page("lanterne", page("French", "A lantern."))
        found(look("lanterne", "fr"))
        assertEquals(1, net.asked.size)
        found(look("lanterne", "fr"))
        assertEquals(1, net.asked.size)
        // Explained in English now: the French entry is not the English one.
        definitionsIn = "en"
        assertTrue(found(look("lanterne", "fr")).markup.contains("A lantern."))
        assertTrue(net.asked.size > 1)
    }

    @Test fun theLast150EntriesUsedAreKept() {
        for (n in 0..150) net.page("mot$n", page("Français", "Le mot $n.", part = "Nom commun"), wiki = "fr")
        for (n in 0..149) found(look("mot$n", "fr"))
        // mot0 used again: mot1 is now the one used longest ago, and goes when the 151st comes.
        found(look("mot0", "fr"))
        found(look("mot150", "fr"))
        net.asked.clear()
        found(look("mot0", "fr"))
        found(look("mot149", "fr"))
        assertEquals(emptyList<String>(), net.asked)
        found(look("mot1", "fr"))
        assertEquals(listOf(pageUrl("mot1", "fr")), net.asked)
    }

    @Test fun offlineTheCardSaysTheDictionaryCouldNotBeReachedAtOnce() {
        net.down = IOException("Unable to resolve host")
        assertEquals(Strings.Dictionary.NOT_REACHED, notFound(look("Glaives", "en")).note)
        // The word's page and its short definitions, each once, and no more: no plainer form, no other language.
        assertEquals(net.asked.toString(), 2, net.asked.size)
    }

    @Test fun offlineAWordOfAnotherLanguageSaysSoAtOnce() {
        net.down = IOException("Unable to resolve host")
        assertEquals(Strings.Dictionary.NOT_REACHED, notFound(look("s-il", "fr")).note)
        assertEquals(net.asked.toString(), 2, net.asked.size)
    }

    @Test fun offlineARomanianWordSaysTheDictionaryCouldNotBeReached() {
        // Its three dictionaries in a row: once nested, offline it said not found and asked on through every form.
        net.down = IOException("Unable to resolve host")
        assertEquals(Strings.Dictionary.NOT_REACHED, notFound(look("într-un", "ro")).note)
    }

    @Test fun aDictionaryThatAnswersWithAnErrorIsNamedWithItsStatus() {
        net.status = 503
        assertEquals(Strings.Dictionary.refused(503), notFound(look("lantern", "en")).note)
    }

    @Test fun aWordFoundNowhereStopsAfterTwelveAsks() {
        // In a French book Glaives and its forms in French, then in English, then any language: 22 asks unchecked.
        val r = notFound(look("Glaives", "fr"))
        assertNull(r.note)
        assertEquals(net.asked.toString(), 12, net.asked.size)
    }

    @Test fun aLookUpLeftAsksNoMore() {
        net.before = { lookup.cancel() }
        val r = notFound(look("Glaives", "fr"))
        assertNull(r.note)
        assertEquals(net.asked.toString(), 1, net.asked.size)
    }

    private companion object {
        fun pageUrl(word: String, wiki: String = "en") = "https://$wiki.wiktionary.org/api/rest_v1/page/html/$word?redirect=true"
        fun shortUrl(word: String) = "https://en.wiktionary.org/api/rest_v1/page/definition/$word?redirect=true"

        /** A made-up page in Parsoid's shape: one language's section, its sound when given, one sense. */
        fun page(language: String, sense: String, ipa: String? = null, part: String = "Noun"): String {
            val sound = if (ipa == null) "" else
                "<section><h3>Pronunciation</h3><ul><li>IPA: <span class=\"IPA\">$ipa</span></li></ul></section>"
            return "<section><h2 id=\"$language\">$language</h2>$sound<section><h3>$part</h3><ol><li>$sense</li></ol></section></section>"
        }

        /** Made-up short definitions in one language. */
        fun shortJson(language: String, sense: String) =
            """{"$language":[{"partOfSpeech":"Noun","language":"x","definitions":[{"definition":"$sense"}]}]}"""
    }

    /** The review's E: a word no dictionary has took up to twelve asks each time it was tapped. */
    @Test fun aWordNotFoundIsNotAskedForAgain() {
        assertTrue(look("zzyzx", "en") is Lookup.Result.NotFound)
        val asks = net.asked.size
        assertTrue(asks > 0)
        assertNull((look("zzyzx", "en") as Lookup.Result.NotFound).note)
        assertEquals(asks, net.asked.size)
        look("zzyzx", "de")
        assertTrue("another book's language is another question", net.asked.size > asks)
    }

    @Test fun aWordNotFoundWhileADictionaryDidNotAnswerIsAskedForAgain() {
        net.before = { if (it == pageUrl("zzyzx", "en")) throw IOException("offline") }
        look("zzyzx", "en")
        val asks = net.asked.size
        net.before = {}
        look("zzyzx", "en")
        assertTrue(net.asked.size > asks)
    }
}

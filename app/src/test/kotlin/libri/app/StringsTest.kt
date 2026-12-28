package libri.app

import libri.app.kit.Strings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

/**
 * The words the reader sees (kit/Strings): every fixed one in American spelling, with no stray spaces and nothing
 * empty, and the ones made from numbers right in the singular and the plural.
 */
class StringsTest {
    /** Every fixed string of every group in Strings, by its group and name. */
    private fun constants(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun walk(c: Class<*>) {
            for (f in c.declaredFields) {
                if (f.type != String::class.java || !Modifier.isStatic(f.modifiers)) continue
                f.isAccessible = true
                (f.get(null) as? String)?.let { out["${c.simpleName}.${f.name}"] = it }
            }
            c.declaredClasses.forEach { walk(it) }
        }
        walk(Strings::class.java)
        return out
    }

    @Test fun thereAreManyToCheck() {
        // The walk reaches the nested groups: a change that hid them would make the other checks pass on nothing.
        assertTrue(constants().size > 500)
    }

    /** Forgotten once, in 105: the number was raised and About › What's new still ended at 104. */
    @Test fun whatsNewBeginsWithTheReleaseMadeNext() {
        val number = Regex("releaseNumber = (\\d+)").find(File("build.gradle.kts").readText())!!.groupValues[1]
        assertEquals("Version $number", Strings.WhatsNew.RELEASES.first().first)
        assertTrue(File("../docs/releases/$number.md").exists())
    }

    @Test fun everyFixedStringIsInAmericanSpelling() {
        val british = Regex("(?i)(colour|favour|behaviour|honour|neighbour|centre|theatre|\\bgrey\\b|" +
            "\\b(organis|recognis|realis|apologis|minimis|maximis|customis)(e|ed|es|ing|ation)\\b|\\banalyse|licence|travell(ed|ing)|catalogue)")
        val found = constants().filter { british.containsMatchIn(it.value) }
        assertTrue("British spelling: $found", found.isEmpty())
    }

    @Test fun noFixedStringIsEmptyOrHasStraySpaces() {
        val wrong = constants().filter { (name, s) ->
            // The Sync log's lines under a heading are indented on purpose.
            s.isEmpty() || (s != s.trimEnd()) || (s.contains("  ") && !name.startsWith("SyncLog.")) || (s.startsWith(" ") && !name.startsWith("SyncLog."))
        }
        assertTrue("Empty or stray spaces: $wrong", wrong.isEmpty())
    }

    @Test fun countsAreSingularForOneAndPluralForTheRest() {
        assertEquals("1 book", Strings.Library.books(1))
        assertEquals("0 books", Strings.Library.books(0))
        assertEquals("12 books", Strings.Library.books(12))
        assertEquals("1 result", Strings.Search.found(1))
        assertEquals("3 results", Strings.Search.found(3))
        assertEquals("1 day", Strings.Speak.days(1))
        assertEquals("5 days, best 12 days", Strings.Speak.streak(5, 12))
        assertEquals("Remove this book? Its 1 bookmark will be deleted.", Strings.Book.marksGo(1, 1, 0))
        assertEquals("Remove these 2 books? Their 3 bookmarks and 1 highlight will be deleted.", Strings.Book.marksGo(2, 3, 1))
        assertEquals("Remove this audiobook? Its 2 bookmarks will be deleted.", Strings.Listen.bookmarksGo(1, 2))
    }

    @Test fun aSpokenTimeSaysHoursAndMinutesAsTheyAre() {
        assertEquals("less than a minute", Strings.Speak.duration(59_000))
        assertEquals("1 minute", Strings.Speak.duration(60_000))
        assertEquals("42 minutes", Strings.Speak.duration(42 * 60_000L))
        assertEquals("1 hour", Strings.Speak.duration(60 * 60_000L))
        assertEquals("1 hour 3 minutes", Strings.Speak.duration(63 * 60_000L))
        assertEquals("2 hours 1 minute", Strings.Speak.duration(121 * 60_000L))
    }

    @Test fun theSleepTimerSaysAnHourAndAMinuteInWords() {
        assertEquals("Stops in an hour", Strings.Player.stopsIn(60))
        assertEquals("Stops in a minute", Strings.Player.stopsIn(1))
        assertEquals("Stops in 15 minutes", Strings.Player.stopsIn(15))
    }

    @Test fun aRefusedPairingSaysHowManyPlacesMatched() {
        assertEquals("Only 2 of the 3 places needed matched. The audiobook may be abridged or have music under the voice.",
            Strings.Sync.refusedSome(2))
        assertEquals("This needs an offline voice for French, and this phone has none.", Strings.Sync.noVoice("French"))
    }
}

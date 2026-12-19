package libri.engine

import libri.engine.book.checkedLanguage
import libri.engine.book.languageSample
import libri.engine.epub.EpubBook
import libri.engine.io.ArraySource
import libri.engine.io.Zip
import libri.engine.text.TextLanguage
import libri.engine.xml.Name
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A book's language checked against its text: a stated language the text plainly contradicts gives way to the text's,
 * and a doubtful case keeps the stated one. The passages are made up here, a few sentences in each language said again
 * to make a page.
 */
class TextLanguageTest {
    private fun page(text: String, times: Int = 4) = (1..times).joinToString(" ") { text }

    private val english = page("The old man walked to the edge of the river and looked at the water. It was cold, and he had not eaten " +
        "since the morning. His dog sat beside him in the grass. She was quiet, but her eyes were bright with the light of the " +
        "evening. He thought of the house that he had left and of the people who waited for him there.")
    private val french = page("Le vieil homme marchait le long de la rivière et regardait l'eau. Il faisait froid et il n'avait pas mangé " +
        "depuis le matin. Son chien était assis dans l'herbe à côté de lui. Elle ne disait rien, mais ses yeux brillaient dans la " +
        "lumière du soir. Il pensait à la maison qu'il avait quittée et aux gens qui l'attendaient.")
    private val german = page("Der alte Mann ging zum Ufer des Flusses und sah auf das Wasser. Es war kalt, und er hatte seit dem Morgen " +
        "nichts gegessen. Sein Hund saß neben ihm im Gras. Sie war still, aber ihre Augen leuchteten im Licht des Abends. Er dachte " +
        "an das Haus, das er verlassen hatte, und an die Menschen, die dort auf ihn warteten.")
    private val spanish = page("El viejo caminó hasta la orilla del río y miró el agua. Hacía frío y no había comido desde la mañana. Su " +
        "perro estaba sentado a su lado en la hierba. No decía nada, pero sus ojos brillaban con la luz de la tarde. Pensaba en la " +
        "casa que había dejado y en la gente que lo esperaba allí.")
    private val portuguese = page("O velho caminhou até a beira do rio e olhou para a água. Fazia frio e ele não tinha comido desde a " +
        "manhã. O seu cão estava sentado ao lado dele na relva. Não dizia nada, mas os seus olhos brilhavam com a luz da tarde. " +
        "Pensava na casa que tinha deixado e nas pessoas que o esperavam lá.")
    private val russian = page("Старик дошёл до берега реки и посмотрел на воду. Было холодно, и он ничего не ел с самого утра. Его собака " +
        "сидела рядом с ним в траве. Она молчала, но её глаза блестели в вечернем свете. Он думал о доме, который оставил, и о людях, " +
        "которые ждали его там.")
    private val ukrainian = page("Старий дійшов до берега річки і подивився на воду. Було холодно, і він нічого не їв з самого ранку. Його " +
        "собака сиділа поруч із ним у траві. Вона мовчала, але її очі блищали у вечірньому світлі. Він думав про дім, який залишив, і " +
        "про людей, які чекали на нього там.")
    private val greek = page("Ο γέρος περπάτησε ως την άκρη του ποταμού και κοίταξε το νερό. Έκανε κρύο και δεν είχε φάει από το πρωί. " +
        "Ο σκύλος του καθόταν δίπλα του στο γρασίδι.")
    private val japanese = page("老人は川の岸まで歩いて、水を見つめた。寒かったし、朝から何も食べていなかった。犬は草の上で彼のそばに座っていた。", 8)
    private val chinese = page("老人走到河边，看着河水。天气很冷，他从早上起就没有吃东西。他的狗坐在他身边的草地上。", 10)
    private val finnish = page("Vanha mies käveli joen rantaan ja katsoi vettä. Oli kylmä, eikä hän ollut syönyt aamun jälkeen. Hänen " +
        "koiransa istui hänen vierellään ruohikossa. Se oli hiljaa, mutta sen silmät loistivat illan valossa. Hän ajatteli taloa, " +
        "jonka oli jättänyt, ja ihmisiä, jotka odottivat häntä siellä.")

    @Test fun anEnglishTextMarkedRussianIsEnglish() {
        // An English novel whose package said "ru": it asked for a Russian voice.
        assertEquals("en", TextLanguage.checked("ru", english))
    }

    @Test fun aTextThatAgreesKeepsItsTagAsWritten() {
        assertEquals("en-GB", TextLanguage.checked("en-GB", english))
        assertEquals("fr", TextLanguage.checked("fr", french))
        assertEquals("de-AT", TextLanguage.checked("de-AT", german))
        assertEquals("ru", TextLanguage.checked("ru", russian))
        assertEquals("ja", TextLanguage.checked("ja", japanese))
    }

    @Test fun aLatinTextPlainlyInAnotherLatinLanguageTakesThatLanguage() {
        assertEquals("fr", TextLanguage.checked("en", french))
        assertEquals("en", TextLanguage.checked("de", english))
        assertEquals("de", TextLanguage.checked("es", german))
    }

    /** Made up for the test: plain Romanian of everyday words. */
    private val romanian = page("Bătrânul a mers la marginea râului și s-a uitat în apă. Era frig, iar el nu mâncase nimic de " +
        "dimineață. Câinele lui era lângă el și se uita la păsări, care zburau pe deasupra casei din vale. Nu mai era nimeni pe drum.")

    @Test fun aRomanianTextMarkedEnglishIsRomanian() {
        assertEquals("ro", TextLanguage.checked("en", romanian))
        assertEquals("ro", TextLanguage.checked("ro", romanian))
    }

    @Test fun aCyrillicTextMarkedEnglishIsRussianOrUkrainianByItsLetters() {
        assertEquals("ru", TextLanguage.checked("en", russian))
        assertEquals("uk", TextLanguage.checked("en", ukrainian))
        // A Cyrillic language the text can be written in stands: the script alone cannot tell Russian from Bulgarian.
        assertEquals("bg", TextLanguage.checked("bg", russian))
    }

    @Test fun otherScriptsAreTheirLanguages() {
        assertEquals("el", TextLanguage.checked("en", greek))
        assertEquals("ja", TextLanguage.checked("zh", japanese))
        assertEquals("zh", TextLanguage.checked("en", chinese))
        // Han alone may be Japanese: a book saying so is believed.
        assertEquals("ja", TextLanguage.checked("ja", chinese))
    }

    @Test fun aLatinTextOfAnUntoldLanguageUnderAnotherScriptsTagIsLeftUnnamed() {
        // Finnish has none of the small words counted: the text cannot name it, and Russian it is not.
        assertEquals("", TextLanguage.checked("ru", finnish))
        // Marked Finnish, it stays Finnish: a Latin language the counts do not know is not overruled.
        assertEquals("fi", TextLanguage.checked("fi", finnish))
    }

    @Test fun anEmptyTagTakesTheTextsLanguageWhereItNamesOne() {
        assertEquals("en", TextLanguage.checked("", english))
        assertEquals("ru", TextLanguage.checked("", russian))
        assertEquals("", TextLanguage.checked("", finnish))
    }

    @Test fun aShortSampleLeavesTheTag() {
        assertEquals("ru", TextLanguage.checked("ru", "The end."))
        assertNull(TextLanguage.guess("The end.", ""))
    }

    @Test fun neighborLanguagesAreToldApartOnlyWhenTheStatedOnesWordsAreScarce() {
        // A Spanish page has Portuguese's small words at under a third of its own: the tag gives way. Portuguese the same.
        assertEquals("es", TextLanguage.checked("pt", spanish))
        assertEquals("pt", TextLanguage.checked("es", portuguese))
        // Italian's small words on the Spanish page are more than a third of Spanish's: doubtful, the tag stands.
        assertEquals("it", TextLanguage.checked("it", spanish))
    }

    @Test fun aBookMarkedRussianWithEnglishChaptersIsEnglish() {
        val epub = Books.epub(listOf("<p>Copyright.</p>", "<p>$english</p>", "<p>$english $english</p>"), language = "ru")
        val book = EpubBook(Zip(ArraySource(epub)), Name.interner())
        assertEquals("ru", book.details.language)
        assertEquals("en", book.checkedLanguage())
    }

    @Test fun theSampleIsTheLargestChaptersBodyNotItsStyles() {
        // A Russian chapter whose head holds a sheet of more Latin letters than its body has Cyrillic ones: the sheet is
        // not part of the sample, and the small English copyright page is not among the largest chapters.
        val sheet = "<style>" + "p.chapter-opening { font-family: serif; text-indent: none; margin-bottom: auto } ".repeat(60) + "</style>"
        val chapter = Books.chapter("<p>$russian</p>", head = sheet).toByteArray()
        val epub = Books.epub(listOf("<p>A note in English for the copyright page.</p>"), language = "ru",
            extra = mapOf("OEBPS/text/s.xhtml" to chapter), items = "<item id=\"s\" href=\"text/s.xhtml\" media-type=\"application/xhtml+xml\"/>",
            spine = "<itemref idref=\"c0\"/><itemref idref=\"s\"/>")
        val book = EpubBook(Zip(ArraySource(epub)), Name.interner())
        val sample = book.languageSample()
        assertTrue(sample.contains("Старик"))
        assertFalse(sample.contains("font-family"))
        assertEquals("ru", book.checkedLanguage())
    }
}

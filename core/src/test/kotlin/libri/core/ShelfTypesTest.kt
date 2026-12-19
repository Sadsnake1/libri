package libri.core

import libri.core.library.ShelfFilter
import libri.core.library.ShelfSort
import libri.core.library.audioType
import libri.core.library.shelfDiffers
import libri.core.library.shelfType
import libri.core.reader.DEFAULT_SETTINGS
import libri.core.reader.parseSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Read shelf's file-type filter, and the Listen shelf's. */
class ShelfTypesTest {
    @Test fun kindsFoldTogether() {
        assertEquals("fb2", shelfType("fbz"))
        assertEquals("mobi", shelfType("azw"))
        assertEquals("epub", shelfType("epub"))
    }

    @Test fun hiddenTypesAreKeptAndCleaned() {
        val saved = DEFAULT_SETTINGS.copy(shelfHiddenTypes = listOf("pdf", "cbz")).toJson()
        assertEquals(listOf("pdf", "cbz"), parseSettings(saved).shelfHiddenTypes)
        val odd = DEFAULT_SETTINGS.toJson() + ("shelfHiddenTypes" to listOf("pdf", "pdf", "exe", 3))
        assertEquals(listOf("pdf"), parseSettings(odd).shelfHiddenTypes)
        assertEquals(emptyList<String>(), parseSettings(emptyMap<String, Any?>()).shelfHiddenTypes)
    }

    @Test fun anAudiobooksTypeIsItsFilesExtension() {
        assertEquals("m4b", audioType("Some Book.M4B"))
        assertEquals("mp3", audioType("01 - Part One.mp3"))
        assertEquals("audio", audioType("no extension"))
    }

    @Test fun theListenShelfsHiddenTypesAreKeptAndCleaned() {
        val saved = DEFAULT_SETTINGS.copy(audioHiddenTypes = listOf("mp3", "m4b")).toJson()
        assertEquals(listOf("mp3", "m4b"), parseSettings(saved).audioHiddenTypes)
        val odd = DEFAULT_SETTINGS.toJson() + ("audioHiddenTypes" to listOf("MP3", "mp3", "", 3))
        assertEquals(listOf("mp3"), parseSettings(odd).audioHiddenTypes)
        assertEquals(emptyList<String>(), parseSettings(emptyMap<String, Any?>()).audioHiddenTypes)
    }

    @Test fun hiddenTypesCountAsAFilter() {
        assertFalse(shelfDiffers(ShelfSort.RECENT, false, ShelfFilter.ALL).filter)
        assertTrue(shelfDiffers(ShelfSort.RECENT, false, ShelfFilter.ALL, listOf("pdf")).filter)
    }
}

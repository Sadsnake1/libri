package libri.app.kit

import libri.core.reader.Script
import libri.core.util.StepTime
import java.util.Locale

/**
 * Every word the reader sees, in plain English, grouped by screen (no string resources). Sentences with a number in
 * them are functions, so "1 book" and "2 books" are both right.
 */
object Strings {
    const val APP = "Libri"

    object Library {
        /** A finished book's pill on its cover. */
        const val PILL_DONE = "Done"
        const val CHIP_NOT_STARTED = "Not started"
        /** A list row's state (ShelfRow): not begun, or finished on a day. */
        const val ROW_NOT_STARTED = "Not started"
        fun rowFinished(day: String): String = "Finished $day"
        const val CHIP_FINISHED = "Finished"
        // The shelf's selection (books picked by holding a cover).
        const val PICK_STOP = "Stop selecting"
        const val PICK_ALL = "All"
        const val PICK_NONE = "None"
        const val PICK_DETAILS = "Details"
        const val PICK_SHARE = "Share"
        const val PICK_FINISHED = "Finished"
        const val PICK_UNFINISHED = "Unfinished"
        const val PICK_REMOVE = "Remove"
        fun picked(n: Int): String = "$n selected"
        const val SEARCH = "Search…"
        const val READ = "Read"
        const val LISTEN = "Listen"
        const val STATS = "Stats"
        const val ADD = "Add books and audiobooks"
        const val SORT = "Sort and filter"
        const val SETTINGS = "Settings"
        /** The empty shelf's first key. */
        const val ADD_A_BOOK = "Add a book"
        const val ADD_BOOKS = "Add books"
        const val ADD_FOLDER = "Add a folder"
        /** The search's page with nothing found. */
        const val NOTHING_FOUND = "No books or audiobooks match your search."
        const val NO_BOOKS = "No books."
        fun books(n: Int): String = if (n == 1) "1 book" else "$n books"
        fun added(n: Int): String = if (n == 1) "1 book added" else "$n books added"
        fun addedFromFolders(books: Int, audiobooks: Int): String = when {
            books == 0 && audiobooks == 0 -> Listen.NOTHING_NEW
            audiobooks == 0 -> added(books)
            books == 0 -> Listen.added(audiobooks)
            else -> "${books(books)} and ${Listen.audiobooks(audiobooks)} added"
        }
        fun adding(done: Int, total: Int): String = if (total <= 1) "Adding the book…" else "Adding books: $done of $total…"
        /** What adding did, whole; a single failure alone is said as its reason. */
        fun addReport(added: Int, skipped: Int, failed: Int, firstReason: String?, copies: Int): String {
            if (added == 0 && skipped == 0 && failed == 1 && firstReason != null) return firstReason
            if (added == 0 && failed == 0 && skipped > 0) return if (skipped == 1) "This book is on the shelf already" else "These $skipped books are on the shelf already"
            val parts = ArrayList<String>()
            parts += added(added)
            if (skipped > 0) parts += if (skipped == 1) "1 was on the shelf already" else "$skipped were on the shelf already"
            if (failed > 0) parts += (if (failed == 1) "1 could not be added" else "$failed could not be added") + (firstReason?.let { ": $it" } ?: "")
            if (copies > 0) parts += if (copies == 1) "1 is on the shelf as another file too" else "$copies are on the shelf as other files too"
            return parts.joinToString(". ")
        }
        const val FOLDER_EMPTY = "Folder added. No books in it yet: they come in when you put some there."
        /** Before the folder picker. */
        const val FOLDER_NOTE = "Android does not let apps take the Download folder itself. Pick a folder inside it, or add the files."
        const val PICK_A_FOLDER = "Pick a folder"
        const val ADD_THE_FILES = "Add files"
        /** Before the file picker, near Android's limit on lasting permissions. */
        fun grantsNote(most: Int, kept: Int): String =
            "Android keeps $most files picked one by one for an app, and Libri holds $kept. Past that, the books picked first stop opening. A folder takes one for all its books."
        const val ADD_A_FOLDER = "Add a folder"
        const val ADD_FILES_ANYWAY = "Add files anyway"
        fun folderGone(name: String): String = "Libri can no longer read the folder “$name”: its access went, or its card is out. Its books stay on the shelf."
        const val GIVE_ACCESS = "Give access again"
        const val ACCESS_BACK = "Access given again"
        /** The Add sheet's way back to the files left out of lists, a key half a row wide: "Left out: 2"; said whole to TalkBack (leftOutSaid). */
        fun leftOut(n: Int): String = "Left out: $n"
        fun leftOutSaid(n: Int): String = "Left out or removed: $n"
        const val FOUND_TITLE = "New in your folders"
        const val NOT_NOW = "Not now"
        /** E-ink offered on an e-reader's first shelf (StillScreenOffer); the other key is NOT_NOW. */
        const val EINK_OFFER = "This looks like an e-ink screen"
        const val EINK_OFFER_WORDS = "E-ink turns off every animation, page turns too, and makes lists turn by the page. You can change it in Settings › General."
        const val TURN_EINK_ON = "Turn E-ink on"
        const val ADDING = "Adding…"
        fun foundLine(books: Int, audiobooks: Int): String {
            val b = if (books == 1) "1 book" else "$books books"
            val a = if (audiobooks == 1) "1 audiobook" else "$audiobooks audiobooks"
            val what = when { audiobooks == 0 -> b; books == 0 -> a; else -> "$b and $a" }
            return "$what not on your shelves yet. Pick the ones to add; the rest are left out until you look again."
        }
        fun addTicked(n: Int): String = if (n == 0) "Add" else "Add $n"
        fun likelyCopy(title: String): String = "Likely a copy of $title"
        fun audiobookFiles(n: Int): String = if (n == 1) "Audiobook, 1 file" else "Audiobook, $n files"
        val FOUND_SORTS = listOf("Newest", "Name", "Type", "Size")
        // The picking screen: a folder's files, to pick what is added.
        fun addFrom(folder: String): String = "Add from $folder"
        const val SEARCH_FILES = "Search the files…"
        const val NO_FILES_MATCH = "No files match."
        fun tickedOf(n: Int, of: Int, size: String): String = "$n of $of ticked" + (if (n > 0) " · $size" else "")
        const val FOLDER_ALL_THERE = "Folder added. Its books are on the shelf already."
        const val FOLDER_KEPT = "Folder added. The files you left out come unticked next time."
        const val TICK_ALL = "All of them"
        const val LEFT_OUT_BEFORE = "Left out before"
        const val REMOVED_BEFORE = "Removed from the library before"
        /** A rescan that found only books taken off the shelf still in the folders. */
        fun removedFound(n: Int): String = if (n == 1) "1 removed book is still in your folders" else "$n removed books are still in your folders"
        const val AUDIO_TYPE = "Audio"
        /** A found file's line under its name: its type, size, day and folder ("EPUB · 1.2 MB · 3 Dec · Books"). */
        fun foundDetails(vararg parts: String): String = parts.filter { it.isNotEmpty() }.joinToString(" · ")
    }

    object Sort {
        const val TITLE = "Sort and filter"
        const val COVERS = "Covers"
        const val LIST = "List"
        const val SORT = "Sort"
        const val SHOW = "Show"
        const val TYPES = "File types"
        const val RESET = "Reset sort and filter"
    }

    object Book {
        const val FINISHED = "Mark as finished"
        const val NOT_FINISHED = "Mark as not finished"
        const val REMOVED = "Book removed"
        /** The Undo card's words when books are taken off the shelf. */
        fun removed(n: Int): String = if (n == 1) REMOVED else "$n books removed"
        /** Asked before books with marks leave: those go with them, and no Undo brings them back. */
        fun marksGo(n: Int, bookmarks: Int, highlights: Int): String {
            val marks = listOfNotNull(Common.count(bookmarks, "bookmark"), Common.count(highlights, "highlight")).joinToString(" and ")
            return if (n == 1) "Remove this book? Its $marks will be deleted." else "Remove these $n books? Their $marks will be deleted."
        }
        const val CLEAR_SEARCH = "Clear the search"
    }

    /** Words several screens share. */
    object Common {
        /** The facts of a gray line under a row or in a sheet, a spaced dot between them: "Author  ·  EPUB  ·  2 MB". */
        fun apart(facts: List<String>): String = facts.joinToString("  ·  ")
        /** One more fact after those already on such a line: "  ·  2 MB". */
        fun andThen(fact: String): String = "  ·  $fact"
        /** A whole number in US digits, as every number Libri writes. */
        fun whole(n: Int): String = "%d".format(Locale.US, n)
        /** In a book's facts: "Added today". */
        fun added(day: String): String = "Added $day"
        const val BACK = "Back"
        const val REMOVE = "Remove"
        const val CANCEL = "Cancel"
        /** "1 bookmark", "3 bookmarks"; null for none. */
        fun count(n: Int, one: String): String? = when (n) { 0 -> null; 1 -> "1 $one"; else -> "$n ${one}s" }
        /** A paged list's place in its foot, with E-ink on: "2/7". */
        fun nOf(n: Int, of: Int): String = "$n/$of"
        /** The same, to TalkBack. */
        fun pageNOf(n: Int, of: Int): String = "Page $n of $of"
        /** A paged list's keys, to TalkBack. */
        const val PAGE_BACK = "Previous page"
        const val PAGE_ON = "Next page"
    }

    object Reader {
        /** While a book opens past a moment. */
        const val OPENING = "Opening…"
        /** Go to page while the pages are still being counted. */
        const val PAGES_COUNTING = "The pages are still being counted. Try again in a moment."
        /** The one key of a card that only tells something. */
        const val OK = "OK"
        const val BACK = "Back to the library"
        const val BOOKMARK = "Bookmark this page"
        const val MORE = "More"
        const val CONTENTS = "Contents"
        const val TEXT = "Text"
        /** The reading sheet's groups under Text. */
        const val SPACING = "Spacing"
        const val PAGE_GROUP = "Page"
        const val PAPER_AND_INK = "Ink & Paper"
        // Aa › Navigation: how the pages move.
        const val NAVIGATION = "Navigation"
        const val PAGE_TURN = "Page turn"
        const val TURN_TAP = "Tap"
        const val TURN_SCROLL = "Scroll"
        const val TURN_BOTH = "Tap & scroll"
        const val TURN_ANIMATION = "Turn animation"
        const val TURN_SLIDE = "Slide"
        const val TURN_CURL = "Curl"
        const val TURN_NONE = "None"
        const val DIRECTION = "Reading direction"
        const val LTR = "Left to right"
        const val RTL = "Right to left"
        const val LINE = "Line"
        const val WORD = "Word"
        const val LETTER = "Letter"
        const val PARAGRAPH = "Paragraph"
        const val INDENT_SHORT = "Indent"
        const val JUSTIFIED = "Justified"
        const val DROP_CAPS = "Drop caps"
        const val STATUS_BAR = "Status bar"
        const val SIDES = "Sides"
        // The status line's sheet.
        const val STATUS_LEFT = "Left"
        const val STATUS_MIDDLE = "Middle"
        const val STATUS_RIGHT = "Right"
        const val UNDER_PAGE = "Bottom text"
        const val OVER_PAGE = "Top text"
        const val FONT_APP = "Libri's"
        const val FONT_PHONE = "The phone's font"
        /** The status page's two switches, side by side; said whole to TalkBack (STATUS_PROGRESS_SAID, PHONE_STATUS_BAR_SAID). */
        const val STATUS_PROGRESS = "Progress bar"
        const val PHONE_STATUS_BAR = "Phone bar"
        const val STATUS_PROGRESS_SAID = "Progress bar under the status bar"
        const val PHONE_STATUS_BAR_SAID = "Phone's status bar while reading"
        const val TOP = "Top"
        const val BOTTOM = "Bottom"
        const val WEIGHT = "Weight"
        const val HYPHENS = "Hyphens"
        const val PAGE_COLOR = "Page"
        const val TEXT_COLOR = "Text"
        // The Color tab.
        const val INK = "Ink"
        const val PAPER = "Paper"
        const val EDGES = "Edges"
        const val DAY = "Day"
        const val NIGHT = "Night"
        const val BRIGHTNESS = "Brightness"
        const val NIGHT_LIGHT = "Night light"
        // The contents drawer's foot steps through the book's files, which are not its chapters: sections.
        const val PREVIOUS_SECTION = "Previous section"
        const val NEXT_SECTION = "Next section"
        const val GO_TO_PAGE = "Go to page"
        const val GO = "Go"
        const val DELETE = "Delete"
        const val FONT = "Font"
        /** Said when a picked font lacks the open book's alphabet (Settings.kt scriptOf). */
        fun noLetters(font: String, script: String): String =
            "$font has no ${if (script == Script.GREEK) "Greek" else "Cyrillic"} letters. They are set in the phone's serif."
        const val SIZE = "Size"
        const val MARGINS = "Margins"
        const val ON = "On"
        const val NO_CONTENTS = "This book has no contents list."
        // A shelf book in a format this version does not read (added by a newer Libri).
        const val FORMAT_NOT_READ = "Libri cannot read this kind of book. Convert it to EPUB to read it here."
        const val REMOVE_BOOKMARK = "Remove the bookmark"
        const val SEARCH_IN_BOOK = "Search in the book"
        /** A book sent from another app, read without being added. */
        const val ADD_TO_SHELF = "Add to the shelf"
        const val BOOK_DETAILS = "Book details"
        /** A chapter that cannot be laid out, passed over. */
        const val PASSED_OVER = "A part of this book is damaged and cannot be shown. Libri passes over it to the next."
        fun passedOver(n: Int): String = if (n == 1) "1 chapter is damaged and passed over." else "$n chapters are damaged and passed over."
        const val RESET = "Reset"
        // A book's pictures (PictureViewer).
        const val PICTURES = "Pictures"
        const val PAGES = "Pages"
        const val PICTURE = "Picture"
        const val LOOKING_FOR_PICTURES = "Looking for pictures…"
        const val NO_PICTURES = "No pictures in this book"
        const val BEFORE_CHAPTERS = "Before the first chapter"
        const val LOADING_PICTURE = "Opening the picture…"
        const val PICTURE_FAILED = "This picture cannot be shown."
        const val BACK_TO_READING = "Back to reading"
        /** The way back after a jump, to the book's page it left. */
        fun backToPage(n: Int): String = "Back to $n"
        const val BACK_CLOSE = "Put the way back away"
        /** While the book is read aloud and another place is looked at: to where the voice is. */
        const val BACK_TO_VOICE = "Back to the voice"
        /** The dim round an open sheet, to TalkBack: a tap there closes it. */
        const val CLOSE_SHEET = "Close"
        const val GO_TO_PICTURE = "Go to the picture"
        const val CLOSE_PICTURE = "Close the picture"
        /** "3 of 12 · The map". */
        fun pictureCount(n: Int, of: Int, words: String): String = if (words.isEmpty()) "$n of $of" else "$n of $of · $words"
        const val RESET_MARGINS = "Reset the margins"
        const val RESET_COLORS = "Reset the colors"
        const val SHARE_COPY = "Share a copy"
        const val MARKED_FINISHED = "Marked as finished"
        const val MARKED_UNFINISHED = "Marked as not finished"
        const val NOT_SHARED = "This book could not be shared. Try again, or share it from your files."
        fun readPercent(percent: Int): String = "$percent% read"
        /** A chapter the book gives no heading, by its place in the reading order. */
        fun chapter(n: Int): String = "Chapter $n"
        /** The contents' first row: the cover, or where the book starts when it has none. */
        const val COVER = "Cover"
        const val BOOK_START = "Start"
        /** The key beside a part in the contents, to TalkBack. */
        fun showPart(title: String): String = "Show what is in $title"
        fun foldPart(title: String): String = "Fold $title"
        fun pageOf(n: Int, of: Int): String = "Page $n of $of"
        /** The drawer's line under the title: "M. Ilves · 54% read". */
        fun readSoFar(author: String, percent: Int): String = if (author.isEmpty()) "$percent% read" else "$author · $percent% read"
        const val READ_SO_FAR = "Read so far"
        /** The level on the brightness hint: "25%". */
        fun levelPercent(percent: Int): String = "$percent%"
        const val AUTO = "Auto"
        const val AUTO_BRIGHTNESS = "Automatic brightness"
        fun pages(page: Int, of: Int): String = "Page $page of $of: go to a page"
        fun pageRange(of: Int): String = "1 to $of"
        fun noSuchPage(of: Int): String = "There is no such page. Pick one from 1 to $of."
    }

    /** Reading and listening at one place: a book paired with its audiobook, and the jumps between them. */
    object Sync {
        const val PAIR_WITH_AUDIOBOOK = "Pair with an audiobook"
        const val PAIR_WITH_BOOK = "Pair with a book"
        const val UNPAIR = "Unpair audiobook"
        /** "From here" takes your place to the other side and opens it. */
        const val LISTEN_FROM_HERE = "Listen from here"
        /** In its place while the book is read aloud: the player, where the voice is. */
        const val OPEN_PLAYER = "Open the player"
        const val READ = "Read from here"
        const val UNPAIRED = "Unpaired"

        // The sheet to pick the other.
        const val PAIR_TITLE = "Read and listen"
        const val PICK_BOOK = "Which book is this audiobook?"
        const val PICK_AUDIO = "Which audiobook reads this book?"
        const val PICK_BOOK_WORDS = "Pick the book, and Libri matches the two, so you can go from one to the other at the same place. " +
            "Matching takes under a minute for most books."
        const val PICK_AUDIO_WORDS = "Pick the audiobook, and Libri matches the two, so you can go from one to the other at the same place. " +
            "Matching takes under a minute for most books."
        const val NO_BOOKS = "There is no book of text in Libri to pair it with."
        const val NO_AUDIOBOOKS = "There is no audiobook in Libri to pair it with."
        const val LIKELY = "Likely"
        const val OTHERS = "The others"
        fun movePair(title: String): String = "“$title” is paired already. Pair it with this one instead?"
        const val MOVE = "Pair this one"
        const val CANCEL = "Cancel"

        // The card of a pair matched by the sound.
        fun pairingLine(what: String, percent: Int, seconds: Long): String = "%s · %d%% · %d:%02d".format(Locale.US, what.trimEnd('…'), percent, seconds / 60, seconds % 60)
        fun pairingStill(what: String, percent: Int): String = "${what.trimEnd('…')} · $percent%"

        // Pairing.
        const val MATCHING = "Matching the audiobook to the book…"
        const val READING_BOOK = "Reading the book…"
        fun place(n: Int, of: Int): String = "Place $n of $of"
        fun cardLine(n: Int, of: Int, doing: String): String = "${place(n, of)} · $doing"
        const val BUSY = "Libri is pairing another book now."
        /** Said when a jump or a new pairing is asked for while Libri still looks for a pair's last places. */
        const val FINISHING = "Libri is still finishing this pairing. Try again in a moment."
        const val DOING_VOICE = "Reading the book aloud"
        const val DOING_SOUND = "Listening to the audiobook"
        const val DOING_LAYING = "Comparing the two"
        fun doing(what: String, seconds: Long): String = "%s · %d:%02d".format(Locale.US, what, seconds / 60, seconds % 60)
        /** With E-ink on, the pairing card's line after the place, in place of what is being done and its seconds. */
        const val DOING_STILL = "Matching"
        const val PAIRED = "Paired"
        /** The pairing card's line from the third place found, while Libri looks for the last places. */
        const val PAIRED_FINISHING = "Paired. Finding the last places…"
        /** Said by TalkBack on a paired audiobook's cover. */
        const val PAIRED_SAID = "paired with its book"
        const val REFUSED = "Libri can't match this audiobook to this book."
        const val REFUSED_NONE = "Nothing in this audiobook matched the book. It may be another edition or another book."
        /** The recording is far too short to be the whole book read: said before any matching, which could not work. */
        const val PART_OF_BOOK = "This audiobook is much shorter than the book, so it reads only part of it. Libri pairs a book with a reading of all of it."
        fun refusedSome(found: Int): String = "Only $found of the 3 places needed matched. The audiobook may be abridged or " +
            "have music under the voice."
        /** A pairing that failed (an error, an unreadable file), not one that found no match. */
        const val WENT_WRONG = "Something went wrong while matching. Try again."
        /** Stopped at its minute with fewer than three places; the next try goes on from there. */
        const val OUT_OF_TIME = "Couldn't match them in three minutes. Try again, and Libri goes on from where it stopped."
        /** Cut off by the window being made again (display or font size changed). */
        const val STOPPED = "Matching stopped. Try again."
        fun noVoice(language: String): String = "This needs an offline voice for $language, and this phone has none."
        const val OPEN_VOICE_SETTINGS = "Voice settings"
        const val NO_VOICE_SETTINGS = "This phone has no screen for its voices."
        const val CLOSE = "Close"
        const val MATCH_AGAIN_ASK = "The book, the audiobook or the voice has changed since they were matched. Match them again?"
        /** For a pair matched by the sound: no voice to blame. */
        const val MATCH_AGAIN_MAP = "The book or the audiobook has changed since they were matched, or what Libri knew of them is gone. Match them again?"
        const val MATCH_AGAIN = "Match again"

        // The headphones on words selected, in a pair an older Libri made.
        const val READ_ALONG_ASK = "An older Libri paired this book. Pair it again to read along, with the words lit as they are read?"
        const val PAIR_AGAIN = "Pair again"
        /** On the card once that is done. */
        const val PAIRED_AGAIN = "Paired. Select a word to listen."
        const val NOT_READ_ALONG = "Libri can't light the words of this book. It stays paired, and the player opens at your place as before."

        // A jump.
        const val FINDING = "Finding this place…"
        // A jump that found nothing: what to try instead (misses come in stretches, so a little further on often works).
        const val NOT_FOUND_PAGE = "Couldn't find this page. Turn the page and try again."
        const val NOT_FOUND_SENTENCE = "Couldn't find this sentence. Pick another, a little further on."
        const val NOT_FOUND_HEARD = "Couldn't find this place. Let it play a little longer, then try again."
        /** Listening in the book: the audiobook has nothing near this page or sentence. */
        const val NOT_READ_HERE = "The audiobook doesn't read this part of the book."
        // A jump that found the place a little before or after the one asked (no sentence of its own outlined): how far,
        // in seconds of the audiobook (negative: before), when it is more than a few.
        fun aboutHere(awayS: Double): String {
            val s = Math.round(Math.abs(awayS))
            return if (s < 5) "About here" else "About here, $s s ${if (awayS < 0) "earlier" else "later"}"
        }
    }

    /** The mini player while listening in the book. */
    object Listening {
        const val PAUSE = "Pause"
        const val PLAY = "Play"
        const val BACK = "Back a sentence"
        const val ON = "Forward a sentence"
        const val SPEED = "Speed"
        const val STOP = "Stop listening"
    }

    /** The Sync log's lines for each pairing and jump: counts, seconds and fits, never the book's text. */
    object SyncLog {
        const val SYNC_PAIRING = "Pairing"
        const val SYNC_TO_AUDIO = "To the audiobook"
        const val SYNC_MAPPING = "Pairing by the sound"
        const val SYNC_CALLED_OFF = "called off"
        const val SYNC_LOOKED_UP = "looked up"
        /** What keeps a pair from being used as it is. */
        fun syncLoose(why: libri.app.audio.Loose): String = "match again: " + when (why) {
            libri.app.audio.Loose.BOOK -> "the book's file is not the one matched"
            libri.app.audio.Loose.AUDIO -> "the audiobook's files, or their lengths, are not the ones matched"
            libri.app.audio.Loose.NO_MAP -> "the pair's map is gone"
            libri.app.audio.Loose.OTHER_MAP -> "the map kept is another pairing's, or damaged"
            libri.app.audio.Loose.SECTIONS -> "the book has another number of sections"
            libri.app.audio.Loose.UNREAD -> "the book could not be read"
        }
        /** A pair's line in Report a problem; `whole`: its map's, null with none. */
        fun syncPairState(mapped: Boolean, whole: Boolean?, there: Boolean, changed: libri.app.audio.Loose?): String =
            (if (!mapped) "by the voice" else if (whole == null) "by the sound, no map" else if (whole) "by the sound, map whole" else "by the sound, map partial") +
                (if (!there) "; its book or audiobook is not in the library" else if (changed != null) "; ${syncLoose(changed)}" else "; both files as matched")
        /** Listening in the book, when it could not begin. */
        const val SYNC_LISTENING = "Listening in the book"
        fun syncMap(seconds: Double, beads: Int, sureScouts: Int, scouts: Int, sure: Int, clips: Int, whole: Int, islands: Int, share: Double): String =
            "%.1f hours, %,d letter sounds; scouts sure %d of %d; clips sure %d of %d, %d over the whole text; %d stretches, %.0f%% of the audiobook"
                .format(Locale.US, seconds / 3600, beads, sureScouts, scouts, sure, clips, whole, islands, 100 * share)
        fun syncPart(seconds: Double, beads: Int, heardMinutes: Double, sure: Int, samples: Int): String =
            "%.1f hours, %,d letter sounds; paired from %.0f minutes of its sound: samples sure %d of %d"
                .format(Locale.US, seconds / 3600, beads, heardMinutes, sure, samples)
        /** The minutes of its sound an earlier try had heard, and those heard now. */
        fun syncSound(kept: Double, heard: Double): String = "  sound: %.0f minutes kept from before, %.0f newly heard".format(Locale.US, kept, heard)
        /** The rest of a pair made from part of its sound, heard after; and a place heard for a jump meanwhile. */
        const val SYNC_FILLING = "The rest of a pairing"
        fun syncFilled(from: Double, to: Double, sure: Int, clips: Int, percent: Double): String =
            "from %.0f minutes heard to %.0f, all of it; clips sure %d of %d, %.0f%% of the audiobook".format(Locale.US, from, to, sure, clips, percent)
        fun syncFillingStopped(from: Double, to: Double, why: libri.app.audio.Filling.End?): String =
            "from %.0f minutes heard to %.0f; stopped: ".format(Locale.US, from, to) + when (why) {
                libri.app.audio.Filling.End.ANOTHER_PAIRING -> "another pairing was begun"
                libri.app.audio.Filling.End.ANOTHER_BOOK -> "another pair was opened"
                libri.app.audio.Filling.End.NO_PAIR -> "the two are no pair any more"
                null -> "its sound could not be read on"
            } + if (why == libri.app.audio.Filling.End.NO_PAIR) "" else "; it goes on when the book is next opened"
        private fun waitsFor(why: libri.app.audio.Filling.Wait) = when (why) {
            libri.app.audio.Filling.Wait.WARM -> "the phone was warm"
            libri.app.audio.Filling.Wait.LOW -> "the battery was low"
            libri.app.audio.Filling.Wait.AWAY -> "Libri was not on the screen, off the charger"
        }
        fun syncWaited(why: libri.app.audio.Filling.Wait, seconds: Double): String = "; waited %.0f s, as %s".format(Locale.US, seconds, waitsFor(why))
        /** The battery at its start and its end, whatever else the phone did meanwhile. */
        fun syncBattery(from: Int?, to: Int?): String = if (from == null || to == null) "" else "; the battery from %d to %d mAh".format(Locale.US, from, to)
        fun syncWaits(why: libri.app.audio.Filling.Wait): String = "the rest of a pairing waits, as ${waitsFor(why)}"
        const val SYNC_HEARD_FOR = "A place not heard yet"
        fun syncHeardFor(stretches: Int, all: Double, unpacking: Double, hearing: Double, magnets: Double, searching: Double): String =
            "its sound heard for it, stretches: %d; waiting %.2f s, unpacking %.2f s, hearing %.2f s, preparing the magnets %.2f s, searching %.2f s"
                .format(Locale.US, stretches, (all - unpacking - hearing - magnets - searching).coerceAtLeast(0.0), unpacking, hearing, magnets, searching)
        fun syncMapTimes(unpacking: Double, hearing: Double, matching: Double, decoders: Int, fast: Boolean): String =
            "  unpacking %.1f s with %d decoders, hearing %.1f s, searching and nailing %.1f s, %s"
                .format(Locale.US, unpacking, decoders, hearing, matching, if (fast) "fast rows" else "plain rows")
        const val SYNC_TO_BOOK = "To the book"
        fun syncWhen(at: Long, version: String): String =
            if (at == 0L) "(an older Libri: when is not kept)" else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(java.util.Date(at)) + ", Libri $version"
        fun syncEntry(way: String, found: Boolean, fit: Double, wide: String, voiceMinutes: Double): String =
            "$way: ${if (found) "found" else "not found"}" + (if (!fit.isNaN()) ", fit %.2f".format(Locale.US, fit) else "") +
                (if (wide.isNotEmpty()) ", $wide" else "") + ", %.1f voice minutes".format(Locale.US, voiceMinutes)
        fun syncSeconds(voice: Double, decoding: Double, laying: Double, all: Double): String =
            "  voice %.2f s, decoding %.2f s, features and laying-over %.2f s; all %.2f s".format(Locale.US, voice, decoding, laying, all)
        fun syncSpan(seconds: Double): String = "searched %.0f s each side".format(Locale.US, seconds)
        fun syncToAudioNote(agree: Int, far: Boolean, mirrored: Boolean = false): String = "other windows agreeing: $agree" +
            (if (far) "; found far from its guess" else "") + (if (mirrored) "; its own window did not fit, read from a window beside it" else "")
        fun syncToBookNote(agree: Int, minutes: Int): String = "other windows agreeing: $agree; voice minutes read: $minutes"
        /** A jump to the audiobook landed on a sentence near the one asked; `minutes`: the stretches of the voice it took. */
        fun syncBesideAudio(sentences: Int, minutes: Int): String =
            "landed beside: ${Math.abs(sentences)} sentence${if (Math.abs(sentences) == 1) "" else "s"} ${if (sentences < 0) "before" else "after"} the one asked; stretches of the voice: $minutes"
        /** A jump from where one before it landed beside: landed there again, with no search. */
        fun syncRemembered(awayS: Double): String = "landed where a jump from here landed before, %.0f s %s, with no search".format(Locale.US, Math.abs(awayS), if (awayS < 0) "earlier" else "later")
        /** A jump to the book landed on the sentence spoken `seconds` from the second asked. */
        fun syncBesideBook(seconds: Double): String = "landed beside: the sentence spoken %.0f s %s".format(Locale.US, Math.abs(seconds), if (seconds < 0) "before" else "after")
        /** A second of the audiobook as h:mm:ss. */
        fun syncClock(seconds: Double): String {
            val t = maxOf(0L, Math.round(seconds))
            return "%d:%02d:%02d".format(Locale.US, t / 3600, t % 3600 / 60, t % 60)
        }
        fun syncFromBook(character: Double, percent: Double, guess: Double): String =
            "from character %,.0f (%.1f%% of the book), guessed at %s".format(Locale.US, character, percent, syncClock(guess))
        fun syncFromAudio(seconds: Double, character: Double, percent: Double): String =
            "from %s, guessed at character %,.0f (%.1f%% of the book)".format(Locale.US, syncClock(seconds), character, percent)
        fun syncLandedInAudio(seconds: Double): String = "landed at ${syncClock(seconds)}"
        fun syncLandedInBook(character: Double, percent: Double): String = "landed at character %,.0f (%.1f%% of the book)".format(Locale.US, character, percent)
        /** Why a jump found nothing: the step that refused it, and the best fit against the bar. */
        fun syncMissed(why: libri.core.sync.Search.Miss, bar: Double, best: Double, last: Double): String {
            val step = when (why) {
                libri.core.sync.Search.Miss.OUTSIDE -> "the place guessed is at the sound's very start or end"
                libri.core.sync.Search.Miss.NO_FIT -> "no window fit"
                libri.core.sync.Search.Miss.MOVED_OFF -> "a window fit, but not over the sentence; laid where the sentence should be, it fit %.2f".format(Locale.US, last)
                libri.core.sync.Search.Miss.UNSETTLED -> "the sentence's start did not settle (the last fit %.2f)".format(Locale.US, last)
                libri.core.sync.Search.Miss.FAR_ALONE -> "found far from its guess, and no window beside it agreed"
                libri.core.sync.Search.Miss.ADRIFT -> "the window at that second did not fit, and the best ones led nowhere"
                libri.core.sync.Search.Miss.PAST_TEXT -> "the place guessed is outside the part of the book read for the jump"
            }
            val fit = if (best.isNaN()) "no window laid in full" else "best fit %.2f, believed under %.2f".format(Locale.US, best, bar)
            return "$step; $fit"
        }
        fun syncPairingNote(found: Int, of: Int, alpha: Double, sentences: Int): String = "places found $found of $of, bands %.1f, %d sentences".format(Locale.US, alpha, sentences)
        fun syncPairedAtMinute(found: Int, of: Int, alpha: Double, sentences: Int): String =
            "accepted when its three minutes were up: places found $found of $of, bands %.1f, %d sentences".format(Locale.US, alpha, sentences)
        /** The entry's own seconds are its end's. */
        fun syncAnswered(seconds: Double, alpha: Double, end: String): String =
            "answered at the third place after %.2f s, bands %.1f; its end: %s".format(Locale.US, seconds, alpha, end)
        fun syncAnsweredThenStopped(seconds: Double, alpha: Double, places: Int, of: Int, why: String): String =
            "answered at the third place after %.2f s; the search behind it stopped (%s): the pair stands as kept then, places found %d of %d, bands %.1f"
                .format(Locale.US, seconds, why, places, of, alpha)
        const val SYNC_BEHIND_CALLED_OFF = "called off, or Libri's window went"
        const val SYNC_END_UNSAVED = "its end could not be saved"
        const val SYNC_ANSWER_UNSAVED = "the pair found at the third place could not be saved"
        fun syncAnsweredThenUnpaired(seconds: Double, alpha: Double, end: String): String =
            "answered at the third place after %.2f s, bands %.1f; unpaired or removed before its end (%s)".format(Locale.US, seconds, alpha, end)
        fun syncOutOfTime(found: Int, of: Int, alpha: Double, looks: Int, sentences: Int): String =
            "out of time at three minutes: places found $found of $of, bands %.1f, %d of the first place's looks finished, %d sentences".format(Locale.US, alpha, looks, sentences)
        fun syncNoFurther(outOfTime: String): String = "$outOfTime; no further than the try before it, so it ends as can't match"
        const val SYNC_OUT_OF_TIME_EARLY = "out of time at three minutes, before the search began"
        fun syncLastBand(alpha: Double): String = "  bands %.1f tried first: this voice's last pairing ended with it".format(Locale.US, alpha)
        fun syncWentOn(places: Int, alpha: Double, looks: Int): String =
            "  went on from the try before: %d %s kept, bands %.1f, %d of the first place's looks finished".format(Locale.US, places, if (places == 1) "place" else "places", alpha, looks)
        fun syncChapters(aimed: Boolean, marks: Int, sections: Int): String =
            (if (aimed) "  aimed by chapters" else "  not aimed by chapters") + ": $marks marks or files against $sections sections, " +
                (if (aimed) "trusted" else "not trusted")
        private fun syncWidth(seconds: Double): String = if (seconds < 60) "%.0f s".format(Locale.US, seconds) else "%.0f min".format(Locale.US, seconds / 60)
        private fun syncWhy(why: libri.core.sync.Search.Miss): String = when (why) {
            libri.core.sync.Search.Miss.OUTSIDE -> "at the sound's very start or end"
            libri.core.sync.Search.Miss.NO_FIT -> "no window fit"
            libri.core.sync.Search.Miss.MOVED_OFF -> "a window fit, not over the sentence"
            libri.core.sync.Search.Miss.UNSETTLED -> "the sentence's start did not settle"
            libri.core.sync.Search.Miss.FAR_ALONE -> "far from its guess, and alone"
            libri.core.sync.Search.Miss.ADRIFT -> "led nowhere"
            libri.core.sync.Search.Miss.PAST_TEXT -> "outside the part of the book read"
        }
        /** One look of a pairing. `other`: the character of another sentence of the minute it was found on (NaN: its own). */
        fun syncTry(percent: Double, span: Double, alpha: Double, why: libri.core.sync.Search.Miss?, best: Double, off: Double, other: Double = Double.NaN): String =
            "  at %.0f%%, %s each side, bands %.1f: %s".format(Locale.US, percent, syncWidth(span), alpha, if (why == null) "found" else syncWhy(why)) +
                (if (other.isNaN()) "" else " on another sentence of its minute, character %,.0f".format(Locale.US, other)) +
                (if (best.isNaN()) "" else "; best fit %.2f, %+.0f s from the guess".format(Locale.US, best, off))
        fun syncUnordered(percent: Double, character: Double, seconds: Double): String =
            "  at %.0f%%: found at character %,.0f, %s, against the order of the places found before it: not kept".format(Locale.US, percent, character, syncClock(seconds))
        fun syncSoundFile(file: Int, mime: String, rate: Int, channels: Int, media3: Boolean, asked: Double, given: Double, seekMs: Long): String =
            "  sound, file ${file + 1}: $mime, $rate Hz, $channels ${if (channels == 1) "channel" else "channels"}, " +
                (if (media3) "Media3's reader" else "the phone's reader") + "; %.0f s asked, %.0f s given; slowest seek %d ms".format(Locale.US, asked, given, seekMs)
        fun syncVoices(names: List<String>, fits: List<Double>, kept: Int): String =
            "  the voices at the first place: " + names.indices.joinToString { k ->
                val f = fits.getOrNull(k) ?: Double.NaN
                if (f.isNaN()) "${names[k]} read nothing" else "%s %.2f".format(Locale.US, names[k], f)
            } + "; went on with ${names.getOrElse(kept) { "?" }}"
        /** The model's own time, for how long it takes on this phone: in all, and for a minute of sound or voice. */
        fun syncModel(ms: Double, seconds: Double): String =
            "through the model: %.0f s of sound and voice in %.2f s, %.0f ms a minute".format(Locale.US, seconds, ms / 1000, ms * 60 / seconds)
        fun syncVoiceLine(name: String, read: Int, blank: Int, tooLong: Int, failed: Int, timedOut: Int, perSecond: Double): String =
            "  voice $name: $read sentences read, $blank blank, $tooLong too long, $failed failed, $timedOut timed out" +
                (if (perSecond > 0) "; %.0f characters a second".format(Locale.US, perSecond) else "")
        fun syncPartOfBook(perSecond: Double): String =
            "  not matched: %.0f characters a second of the audiobook, so it reads only part of the book".format(Locale.US, perSecond)
        fun syncBookLine(sentences: Int, chars: Long, notes: Long, perSecond: Double): String =
            "  book: %,d sentences, %,d characters, %,d left out as notes; %.1f characters a second of the audiobook".format(Locale.US, sentences, chars, notes, perSecond)
        fun syncLeftScreen(times: Int, at: List<Double>): String = when (times) {
            0 -> "  Libri stayed on the screen"
            1 -> "  Libri left the screen once meanwhile"
            else -> "  Libri left the screen $times times meanwhile"
        } + (if (at.isEmpty()) "" else ", " + at.joinToString(", ") { "%.0f s".format(Locale.US, it) } + " into its minute")
        /** How many times the pairing's card was placed: a handful is right, hundreds would be a loop. */
        fun syncCardPlaced(times: Int): String = if (times == 1) "  the card was placed once" else "  the card was placed $times times"
        const val SYNC_BOOK_UNREAD = "the book could not be opened"
        const val SYNC_NO_MEMORY = "not enough memory"
        const val SYNC_VOICE_STOPPED = "the voice stopped answering"
        const val SYNC_NO_PLACE = "the place names no sentence of the book"
        const val SYNC_DIFFERS_BOOK = "match again: the book's file is not the one matched"
        const val SYNC_DIFFERS_AUDIO = "match again: the audiobook's files are not the ones matched"
        fun syncDiffersVoice(was: String, now: String): String = "match again: matched with the voice $was, the phone now gives $now"
        fun syncDiffersSections(was: Int, now: Int): String = "match again: the book has $now sections, it had $was"
        fun syncDiffersSection(section: Int, was: Int, now: Int): String =
            "match again: section ${section + 1} has %,d characters, it had %,d".format(Locale.US, now, was)
        const val SYNC_OUT_OF_ORDER = "the place found runs against the order of the places known: gone to, not kept with the pair"
        fun syncNoVoice(language: String): String = "no offline voice for the language $language"
        fun syncLengthsUnmeasured(files: List<Int>): String =
            "the length of " + (if (files.size == 1) "file ${files[0]}" else "files ${files.joinToString(", ")}") + " could not be measured"
        fun syncLengthsUnknown(files: List<Int>): String =
            "match again: the length of " + (if (files.size == 1) "file ${files[0]}" else "files ${files.joinToString(", ")}") + " is not known"
        fun syncFewSentences(n: Int): String = "only $n sentences"
        fun syncCancelled(place: Int, of: Int, alpha: Double): String =
            if (place == 0) "cancelled before the matching began" else "cancelled at place $place of $of, bands %.1f".format(Locale.US, alpha)
        fun syncFailed(what: String, why: String): String = "$what: $why"
    }

    /** Reading a PDF or a comic. */
    object Paged {
        /** The bar's tool in place of Aa and Day or Night, and its sheet's title. */
        const val VIEW = "View"
        const val PDF_PAGES = "PDF pages"
        const val LIGHT_PAGES = "Light"
        const val DARK_PAGES = "Dark"
        const val NO_PAGES = "This comic has no pages."
        const val PASSWORD = "This PDF asks for a password, which Libri cannot take yet. Open it in another app to read it."
        /** A PDF's contents entry without a title. */
        const val UNTITLED = "Untitled"
        /** A PDF's contents entry whose destination is not in the book. */
        const val NOWHERE = "This entry does not lead anywhere in the book"
        /** In a bookmark without words, over a page's search finds. */
        fun page(n: Int): String = "Page $n"
        fun pageIn(title: String, n: Int): String = "$title · page $n"
        /** The page counter in a corner: "12/240". */
        fun counter(n: Int, of: Int): String = "$n/$of"
        /** The same with E-ink on a zoomed page, the part shown first: "Part 2 of 4 · 12/240". */
        fun part(n: Int, of: Int, page: Int, pages: Int): String = "Part $n of $of · $page/$pages"
    }

    /** The selection popup, highlights and bookmarks. */
    object Marks {
        const val COPY = "Copy"
        const val COPIED = "Copied"
        const val SEARCH_WEB = "Search the web"
        const val TRANSLATE = "Translate"
        const val SHARE = "Share"
        const val HIGHLIGHT = "Highlight"
        /** A highlight color's swatch, to TalkBack. */
        fun highlightIn(color: String): String = "Highlight in " + when (color) { "pink" -> "pink"; "green" -> "green"; else -> "yellow" }
        const val NOT_COPIED = "Could not copy. Try again."
        const val CHAPTERS = "Chapters"
        const val BOOKMARKS = "Bookmarks"
        const val HIGHLIGHTS = "Highlights"
        const val NO_BOOKMARKS = "No bookmarks yet"
        const val NO_HIGHLIGHTS = "No highlights yet"
        const val BOOKMARK = "Bookmark"
        const val DELETE_BOOKMARK = "Delete bookmark"
        const val DELETE_HIGHLIGHT = "Delete highlight"
        /** A mark's place in the drawer: its chapter and how far through the book, "Chapter 3 · 42%". */
        fun where(chapter: String, percent: Int): String = "$chapter · $percent%"
        const val SHARE_HIGHLIGHTS = "Share the highlights"
        const val NO_SHARE = "Nothing on this phone can share that."
        const val LINK_NOT_OPENED = "This link could not be opened. Is there a browser on this phone?"
        const val NOT_SAVED = "That could not be saved. Try again."
    }

    /** The dictionary in the selection popup and its full entry. */
    object Dictionary {
        const val NOT_REACHED = "The dictionary could not be reached. Are you online?"
        fun refused(status: Int): String = "The dictionary answered with an error ($status). Try again in a while."
        const val MORE = "More"
        /** The boxed card's way to the whole entry, at its head's right (Style.separators). */
        const val FULL_ENTRY = "Full entry"
        const val LOOKING_UP = "Looking up…"
        fun moreAbout(word: String): String = "More about $word: the full entry"
        /** The way back to the word looked up before: "Back to harbor". */
        fun backTo(word: String): String = "Back to $word"
        fun noDefinition(word: String): String = "No definition for “$word”."
    }

    /** Translate in the selection popup. */
    object Translate {
        const val TRANSLATING = "Translating…"
        const val TO = "Translate to"
        const val FROM = "Translate from"
        const val BOOK_LANGUAGE = "Which language is this book in?"
        const val NOT_NOW = "Not now"
        const val DOWNLOAD = "Download"
        const val ANOTHER = "Translate to another language"
        const val BY_GOOGLE = "Translated by Google"
        const val COPY = "Copy the translation"
        const val CANNOT_START = "Translation could not start on this phone. It needs Google's services; copy the words to a translator app instead."
        fun tooLong(max: Int): String = "Too long to translate: ${String.format(Locale.UK, "%,d", max)} characters at most."
        fun downloadQuestion(names: String): String = "Download $names to translate offline?"
        fun downloadSize(mb: Int): String = "About $mb MB, once. Then it works with no connection."
        fun needs(names: String): String = "Translating needs $names."
        fun downloading(name: String): String = "Downloading $name…"
        fun notDownloaded(name: String): String = "$name could not be downloaded. Check the connection and try again."
        fun already(name: String): String = "This is already in $name."
        fun failed(from: String, to: String): String = "$from to $to could not be translated on this phone. Try again, or copy the words to a translator app."
        const val OPEN_TRANSLATOR = "Open in translator"
        fun changeFrom(name: String): String = "From $name: change"
        fun changeTo(name: String): String = "To $name: change"
    }

    object Search {
        const val HINT = "Search in this book…"
        const val SEARCHING = "Searching…"
        const val NONE = "No results"
        /** A PDF whose fonts give no letters back (read by Libri itself on Android 13 and 14): nothing could be searched. */
        const val UNREAD = "This PDF's text could not be read on this phone, so it cannot be searched."
        fun found(n: Int): String = if (n == 1) "1 result" else "$n results"
        fun capped(limit: Int): String = "$limit or more results. Add a word to narrow it."
        fun searching(n: Int): String = "Searching… ${found(n)}"
    }

    /** A footnote in its card. */
    object Note {
        const val GO = "Go to the note"
    }

    /** Run Libri Run in the player's cover: what TalkBack says of it. */
    object Game {
        const val NAME = "Run Libri Run"
        const val BACK = "Back to the cover"
        private fun grouped(n: Int): String = String.format(Locale.US, "%,d", n)
        fun ready(best: Int): String = "Run Libri Run. Best ${grouped(best)}. Tap to start."
        fun over(score: Int, best: Int): String = "Run Libri Run. Score ${grouped(score)}, best ${grouped(best)}. Tap to run again."
        fun running(score: Int, best: Int): String = "Run Libri Run. Score ${grouped(score)}, best ${grouped(best)}. Tap to jump."
        const val PLAY = "Play Run Libri Run"
        const val JUMP = "Jump"
    }

    /** The Listen shelf. */
    object Listen {
        /** The empty Listen shelf's first key. */
        const val ADD_ONE = "Add an audiobook"
        const val ADD = "Add audiobooks"
        const val ADD_FOLDER = "Add a folder"
        const val RESCAN = "Rescan folders"
        const val LOOKING_IN_FOLDERS = "Looking through your folders…"
        const val READING_FOLDER = "Reading the folder…"
        const val NONE = "No audiobooks."
        const val PICK_AUDIO = "Pick audio files (M4B, MP3, M4A, AAC, OGG, Opus, FLAC or WAV)"
        const val SPLIT = "Audiobooks in one folder are now listed one by one"
        const val NOTHING_NEW = "Nothing new in your folders"
        fun foundNew(n: Int): String = if (n == 1) "Found 1 new file" else "Found $n new files"
        /** Not the same as finding nothing new. */
        const val FOLDERS_NOT_READ = "Your folders could not be looked through"
        const val REMOVED = "Removed from your library. Its files stay."
        fun removed(n: Int): String = if (n == 1) REMOVED else "$n audiobooks removed. Their files stay."
        /** Asked before audiobooks with bookmarks leave: those go with them, and no Undo brings them back. */
        fun bookmarksGo(n: Int, bookmarks: Int): String {
            val marks = Common.count(bookmarks, "bookmark")
            return if (n == 1) "Remove this audiobook? Its $marks will be deleted." else "Remove these $n audiobooks? Their $marks will be deleted."
        }
        const val MARK_FINISHED = "Mark as finished"
        const val MARK_UNFINISHED = "Mark as not finished"
        fun added(n: Int): String = if (n == 1) "1 audiobook added" else "$n audiobooks added"
        const val FOLDER_EMPTY = "Folder added. No audiobooks in it yet: they come in when you put some there."
        fun addedOne(title: String): String = "Added $title"
        fun audiobooks(n: Int): String = if (n == 1) "1 audiobook" else "$n audiobooks"
    }

    /** Now playing and its sheets. */
    object Player {
        const val BACK = "Back to the library"
        const val MORE = "More"
        const val PLAY = "Play"
        const val PAUSE = "Pause"
        const val PREVIOUS_CHAPTER = "Previous chapter"
        const val NEXT_CHAPTER = "Next chapter"
        const val CONTENTS_LONG = "Chapters and bookmarks"
        const val SLEEP_LONG = "Sleep timer"
        const val SPEED_LONG = "Playback speed"
        const val SLOWER = "A tenth slower"
        const val FASTER = "A tenth faster"
        /** The speed sheet's key back to normal speed, where the Light sheet has its Auto. */
        const val NORMAL_SPEED = "Normal speed"
        const val BOOKMARK = "Bookmark"
        const val BOOKMARK_LONG = "Bookmark this moment"
        const val BOOKMARK_ADDED = "Bookmark added"
        const val BOOKMARK_REMOVED = "Bookmark removed"
        const val CHAPTER_END = "Chapter end"
        /** In place of how far through, once the audiobook was heard to its end. */
        const val FINISHED = "Finished"
        const val POSITION = "Position in chapter"
        /** Under the chapter in the player's box: "12% · 13h 29 left" (the share set bold). */
        fun throughBook(share: String, left: String): String = "$share · $left left"
        /** The chapter line, to TalkBack. */
        fun chapterLineSaid(chapter: String, through: String): String =
            if (through.isEmpty()) "$chapter: chapters and bookmarks" else "$chapter, $through: chapters and bookmarks"
        /** A tool of the foot with its value, to TalkBack: "Playback speed: 1.5×", "Sleep timer: 12:30". */
        fun toolSaid(tool: String, value: String): String = "$tool: $value"
        const val GONE = "This audiobook is no longer in the library. Add it again under Listen."
        const val DAMAGED = "This audiobook would not play. Its file may be damaged: try another copy of it."
        fun damaged(name: String): String = "$name would not play. The file may be damaged: try another copy of it."
        /** A file of a kind this phone cannot play: not called damaged. */
        fun cannotPlay(name: String): String = "This phone cannot play $name: its kind of sound file is not one Android here knows. Convert it to MP3 or M4B to listen."
        const val NOT_LOADED = "This audiobook could not be loaded. Close the player and try again."
        const val CANNOT_OPEN = "Libri cannot open this audiobook"
        fun cannotOpen(one: Boolean, inFolder: Boolean): String = when {
            one && inFolder -> "Android no longer lets Libri read its file, or it was moved. Choose the folder again to go on listening."
            one -> "Android no longer lets Libri read its file, or it was moved. Choose the file again to go on listening."
            inFolder -> "Android no longer lets Libri read its files, or they were moved. Choose the folder again to go on listening."
            else -> "Android no longer lets Libri read its files, or they were moved. Choose the file again to go on listening."
        }
        fun chooseAgain(inFolder: Boolean): String = if (inFolder) "Choose the folder" else "Choose the file"
        fun notThere(inFolder: Boolean): String = if (inFolder) "Its files are not in that folder" else "That is not its file"
        const val NOT_NOW = "Not now"
        fun chapterOf(n: Int, of: Int): String = "Chapter $n of $of"
        /** The way back after a chapter key or a slide: "Back to Ch. 12 · 4:31". */
        fun backTo(chapter: Int, time: String): String = "Back to Ch. $chapter · $time"
        /** Where fewer words fit over the cover. */
        fun backToChapter(chapter: Int): String = "Back to Ch. $chapter"
        fun backToSpoken(chapter: Int, of: Int, time: String): String = "Back to chapter $chapter of $of, $time"
        /** The way back's ×, to TalkBack. */
        const val BACK_CLOSE = "Close"
        fun readBy(narrator: String): String = "Read by $narrator"
        const val CHAPTERS = "Chapters"
        const val BOOKMARKS = "Bookmarks"
        const val NO_BOOKMARKS = "No bookmarks yet"
        const val DELETE_BOOKMARK = "Delete bookmark"
        const val END_OF_CHAPTER = "End of chapter"
        const val SLEEP_OFF = "Sleep timer off"
        const val TURN_OFF = "Turn the timer off"
        const val STOPS_AT_CHAPTER_END = "Stops at the end of this chapter"
        fun stopsIn(minutes: Int): String = if (minutes == 60) "Stops in an hour" else if (minutes == 1) "Stops in a minute" else "Stops in $minutes minutes"
        fun minutesShort(minutes: Int): String = "${minutes}m"
        fun timeLeft(time: String): String = "$time left"
        /** What TalkBack says of minus and plus (a hold is not TalkBack's). */
        const val BACK_10_SPOKEN = "Back 10 seconds"
        const val AHEAD_10_SPOKEN = "Forward 10 seconds"
        /** Said when a file stops the player while the player screen is not open. */
        fun stopped(title: String): String =
            if (title.isEmpty()) "The audiobook stopped: one of its files could not be played." else "$title stopped: one of its files could not be played."
        fun fileGone(name: String): String = "$name is no longer on the phone. It may have been deleted or moved."
        const val PLAY_NEXT_FILE = "Play the next file"
        // The three dots
        const val AUDIOBOOK_DETAILS = "Audiobook details"
        const val SHARE = "Share the audiobook"
        const val NOT_SHARED = "It could not be shared. Try again, or share it from your files."
        const val MARKED_FINISHED = "Marked as finished"
        const val MARKED_UNFINISHED = "Marked as not finished"
        fun files(n: Int): String = if (n == 1) "1 file" else "$n files"
        fun heardPercent(n: Int): String = "$n% heard"
        /** The drawer's line under the title: "Read by J. Hays · 24% heard". */
        fun heardSoFar(who: String, percent: Int): String = if (who.isEmpty()) heardPercent(percent) else "$who · ${heardPercent(percent)}"
        /** The drawer's track, to TalkBack. */
        const val HEARD_SO_FAR = "How far through the audiobook"
        fun length(time: String): String = "$time long"
    }

    object Settings {
        const val TITLE = "Settings"
        /** Said once at the next start after Libri ended on its own (a crash, frozen). */
        const val CLOSED_UNEXPECTEDLY = "Libri closed unexpectedly last time."
        const val REPORT_PROBLEM = "Report a problem"
        // Report a problem (About).
        const val REPORT_TEXT = "Copy the report and paste it on GitHub."
        const val REPORT_PASTE = "No titles or file names in it."
        const val COPY_REPORT = "Copy report"
        const val OPEN_GITHUB = "Open GitHub"
        const val REPORT_COPIED = "Report copied."
        // The report itself, Markdown for a GitHub issue.
        const val REPORT_SUBJECT = "Libri report"
        fun reportTitle(time: String): String = "### Libri report, $time"
        fun reportPhone(version: String, android: String, model: String, width: Int, height: Int, hz: Float, cores: Int, gigabytes: Double): String =
            "Libri $version · Android $android · $model\n$width × $height, %.0f Hz · $cores cores · %.1f GB".format(Locale.US, hz, gigabytes)
        fun reportPhoneMore(code: Long, maker: String, api: Int, dpi: Int, appMegabytes: Int, shader: String): String =
            "version $code, $maker, API $api, $dpi dpi, $appMegabytes MB for an app, $shader"
        /** Which of their ways this phone's PDFs and audiobooks take (PdfDoc.way, AudioDecode.ownWay). */
        fun reportPaths(sExtension: Int, pdfWay: Int, soundOwn: Boolean): String =
            "PDF module update $sExtension, PDF " + when (pdfWay) { 0 -> "by the phone"; 1 -> "by the updated module"; else -> "pictures by the phone, text by Libri" } +
                ", sound " + if (soundOwn) "decoded by pieces" else "decoded in one pass, frames packed where they sound the same"
        const val REPORT_SHADER_ON = "shader on"
        fun reportShaderOff(why: String?): String = "shader off (${why ?: "unknown"})"
        const val REPORT_SETTINGS = "Reading settings"
        fun reportType(font: String, size: Double, weight: Double, line: Double, justified: Boolean, hyphens: Boolean, dropCaps: Boolean): String =
            "Font $font, size $size, weight $weight, line $line; justified $justified, hyphens $hyphens, drop caps $dropCaps"
        fun reportLook(night: Boolean, paper: String, paperScale: Int, ink: String, inkStrength: Int, textOpacity: Int): String =
            "Look ${if (night) "night" else "day"}: paper $paper $paperScale%, ink $ink $inkStrength%, text $textOpacity%"
        fun reportTurns(turn: String, scrolled: Boolean, statusBar: Boolean): String =
            "Turn $turn${if (scrolled) ", scrolled" else ""}; phone's status bar while reading $statusBar"
        const val REPORT_STEPS = "Last steps (oldest first)"
        const val REPORT_NONE = "(none)"
        /** Report a problem: how long the openings and the start took, and the frames drawn late (Timings). */
        const val REPORT_TIMES = "Timings"
        const val REPORT_FRAMES = "Frames past their time"
        const val COLD_START = "Cold start"
        const val STEP_APP = "app started"
        const val STEP_ACTIVITY = "window made"
        const val STEP_FIRST_FRAME = "first frame"
        const val STEP_SCREEN = "screen made"
        const val STEP_RECORD = "record read"
        const val STEP_FILE = "file opened"
        const val STEP_PLACE = "place read"
        const val STEP_PACKAGE = "package read"
        const val STEP_HANDED = "first page handed over"
        const val STEP_INKED = "inked"
        const val STEP_UNCOVERED = "uncovered"
        /** A page's bake in its parts, for the report's timings (FirstBakes). */
        fun bakeParts(text: Long, cover: Long, ink: Long): String = "text $text ms, coverage $cover ms, ink $ink ms"
        /** A paper's bake in its parts. */
        fun paperParts(height: Long, layers: Long): String = "height $height ms, layers $layers ms"
        /** An opening's first two pages' bakes and its paper's (none baked: the paper was ready). */
        fun firstBakes(pages: List<String>, paper: String?): String =
            "First bakes: " + pages.mapIndexed { i, p -> "page ${i + 1} $p" }.joinToString("; ") + "; paper ${paper ?: "ready"}"
        /** Which opening a timeline is: from the book's file or from what was kept open, the first since Libri started or not. */
        fun opening(fromFile: Boolean, first: Boolean): String =
            "Opening (${if (fromFile) "from its file" else "from what was kept"}, ${if (first) "first since start" else "again"})"
        /**
         * One timeline on a line, with the system's animation speed (a scale of 10 makes a 100 ms fade a second):
         * "Opening (…): file opened 12 ms (+12), package read 52 ms (+40); animations ×1".
         */
        fun timeline(what: String, steps: List<StepTime>, animations: Float): String {
            val scale = if (animations % 1f == 0f) Common.whole(animations.toInt()) else "%.1f".format(Locale.US, animations)
            return "$what: " + steps.joinToString(", ") { "${it.name} ${it.sinceZero} ms (+${it.sincePrevious})" } + "; animations ×$scale"
        }
        /** An opening's hyphenation, after its timeline: the words asked for, those not known yet and their time. */
        fun hyphenated(asked: Long, fresh: Long, ms: Long): String = "; hyphenation: $asked words asked, $fresh new in $ms ms"
        /** One screen's frames: "ReaderScreen: 3 of 812 late". */
        fun framesLate(screen: String, late: Int, all: Int): String = "$screen: $late of $all late"
        const val REPORT_CRASH = "Last crash"
        const val REPORT_PAIRS = "Pairs (a book with its audiobook)"
        const val REPORT_SYNC = "Sync log (newest first)"
        /** How Libri last closed, when Android's record shows a bad end the crash log cannot see. */
        const val LAST_CLOSE = "Last close"
        const val EXIT_MEMORY = "Android ended it for memory"
        const val EXIT_FROZEN = "Android ended it, frozen, not answering"
        const val EXIT_NATIVE = "it crashed in native code"
        fun lastExit(why: String, time: String): String = "Libri last closed: $why, $time"
        const val BACK = "Back"
        const val GENERAL = "General"
        const val FONTS = "Fonts"
        const val DICTIONARY = "Dictionary"
        const val TRANSLATION = "Translation"
        const val BACKUP = "Backup"
        const val SUPPORT = "Support"
        const val ABOUT = "About"
        const val TICKED = "Ticked"
        const val NOT_TICKED = "Not ticked"
        const val OPEN = "Open"
        const val CHOSEN = "Chosen"
        const val ON = "On"
        const val OFF = "Off"
        const val REMOVE = "Remove"
        const val CANCEL = "Cancel"
        const val DELETE = "Delete"

        // General: what turns the pages
        const val TURN_WITH = "Turn pages with"
        const val TAP = "Tap"
        const val SWIPE = "Swipe"
        const val VOLUME_KEYS = "Volume keys"
        const val VOLUME_UP = "Volume up goes forward"
        /** The same, short, beside Volume keys. */
        const val UP_FORWARD = "Up goes forward"

        // General
        const val WHILE_READING = "While reading"
        const val KEEP_ON = "Keep screen on"
        const val STILL = "E-ink"
        /** Under the E-ink switch while it is on. */
        const val STILL_SAYS = "E-ink turns off all animations, including page turns."
        const val ORIENTATION = "Orientation"
        const val SYSTEM = "System"
        const val AUTO = "Auto"
        const val PORTRAIT = "Portrait"
        const val LANDSCAPE = "Landscape"
        const val BY_SYSTEM = "Set by the system"

        // Light or dark, at the top of Settings
        const val DAY = "Light"
        const val NIGHT = "Dark"

        // Library
        const val FOLDERS = "Folders"
        const val NO_FOLDERS = "No folders yet"
        const val ONE_BY_ONE = "Picked one by one"
        const val ADD_FOLDER = "Add a folder"
        const val ADD_FILES = "Add files"
        const val RESCAN = "Rescan"
        const val NOT_LOOKED = "Not looked yet"
        const val SHOW_ON_SHELF = "Show on the shelf"
        const val SHELF_BOOKS = "Books"
        const val SHELF_AUDIOBOOKS = "Audiobooks"
        const val YOUR_FOLDERS = "Your folders"
        const val LOOKING_FOR_FILES = "Looking for new files"
        const val REMOVE_FOLDER = "Remove this folder?"
        const val FOLDER_REMOVED = "Folder removed"
        const val FOLDER_NOT_REMOVED = "The folder could not be let go of"
        fun lastLooked(ago: String): String = "Last looked $ago"
        fun removeFolder(name: String, contents: String): String = "\"$name\" and its $contents leave your library. The files stay on your phone."
        fun removeNamed(name: String): String = "Remove $name"

        // Fonts
        const val FONTS_FOLDER = "Your fonts folder"
        const val FONTS_NONE = "Choose a folder to add fonts of your own (.ttf or .otf files)."
        const val CHOOSE_FOLDER = "Choose a folder"
        const val CHANGE = "Change"
        const val CHOOSE_AGAIN = "Choose it again"
        const val FONTS_LOST = "Libri can no longer read this folder."
        const val WITH_LIBRI = "With Libri"
        const val NO_FONTS_FOUND = "No fonts found in this folder"
        // Why a folder font's name is not in its own face, in place of its styles.
        const val FONT_CANNOT_OPEN = "Cannot be opened"
        const val FONT_EMPTY = "Empty file"
        const val FONT_NOT_READ = "Not a font Libri reads"
        const val FONT_GONE = "No longer in the folder"
        const val FONT_NO_ACCESS = "Folder access lost"
        const val NO_FONTS_IN = "No fonts in that folder (TTF, OTF, WOFF)"
        const val FONTS_NOT_READ = "That folder could not be read"
        const val ONE_STAYS = "One font stays on the list"
        fun readingIn(font: String): String = "Books are in $font now"
        const val FONTS_REMOVE = "Remove this folder?"
        fun fonts(n: Int): String = if (n == 1) "1 font" else "$n fonts"
        fun fontsFound(n: Int): String = "${fonts(n)} found"
        fun styles(n: Int): String = if (n == 1) "1 style" else "$n styles"
        fun andMore(n: Int): String = "and $n more"
        fun showOthers(n: Int): String = "Show the other ${fonts(n)}"
        fun fontsRemove(name: String): String = "The fonts in \"$name\" leave Libri. The files stay on your phone, and books set in one of them go back to Literata."

        // Dictionary
        const val LOOK_UP = "Look up a word you select"
        const val DEFINITIONS_IN = "Show definitions in"
        const val BOOK_LANGUAGE = "The book’s language"
        const val ONE_LANGUAGE = "One language"
        const val LANGUAGE = "Language"
        const val LANGUAGES_READ = "Languages you read"
        const val MORE = "More"
        const val MORE_LANGUAGES = "More languages"
        const val SOURCES = "Where the meanings come from"
        fun definitionsIn(name: String): String = "Definitions in $name, change"

        // Translation
        const val TRANSLATE_TO = "Translate to"
        const val SELECTIONS_INTO = "Selections into"
        const val PICK_LANGUAGE = "Pick a language"
        const val ON_THIS_PHONE = "Languages on this phone"
        const val INSIDE_APP = "Inside the app"
        const val TRANSLATION_CREDIT = "Translated by Google, with ML Kit on your phone."
        const val TRANSLATION_CANNOT = "Translation could not start on this phone."
        const val LOOKING = "Looking for the languages…"
        fun translateTo(name: String): String = "Translate to $name, change"
        fun deleteLanguage(name: String): String = "Delete $name?"
        fun deleteLanguageText(name: String): String = "Its file goes from the phone. It comes back, downloaded again, the next time you translate $name."
        fun deleteNamed(name: String): String = "Delete $name"

        // Backup
        const val EXPORT = "Export…"
        const val EXPORT_LONG = "Export the library"
        const val IMPORT = "Import…"
        const val IMPORT_LONG = "Import a library"
        const val IN_BACKUP = "In a backup"
        /** What a backup holds: every store Backup.kt's export writes. */
        val HOLDS = listOf(
            "Shelves, with their covers",
            "Your places in books and audiobooks",
            "Bookmarks and highlights",
            "Reviews and stars",
            "Reading stats",
            "Themes and settings",
            "Your folders",
        )
        const val NOT_IN = "Not in it"
        const val LEAVES = "The files themselves"
        const val WHEN = "When"
        const val ON_PHONE = "On this phone"
        const val AFTER_CHANGE = "Minutes after a change"
        const val IN_FOLDER = "In your first book folder"
        const val NOT_IN_FOLDER_YET = "Not in a book folder yet: it needs a folder added with + › Add a folder."
        const val IMPORT_QUESTION = "Import this library?"
        const val IMPORT_YES = "Import"
        const val SAVE_TO_PHONE = "Save to phone…"
        const val SHARE = "Share…"
        const val SAVED = "Saved"
        const val NOT_EXPORTED = "The library could not be written. Is there room where you chose? Try another place."
        const val BRING_BACK = "Bring your library back?"
        const val BRING_BACK_YES = "Bring back"
        fun every(hours: Int, kept: Int): String = (if (hours == 1) "Every hour" else "Every $hours hours") + (if (kept == 1) ", the newest kept" else ", the newest $kept kept")
        fun lastInFolder(at: String): String = "Last in your book folder $at."
        fun importText(name: String): String =
            "What \"$name\" holds comes in: shelves, places, bookmarks, highlights, reviews, reading stats, themes and settings. It replaces the same things here, " +
                "even where this phone's are newer (a book's place, a month's stats); the rest stays. Libri starts again afterwards."
        fun imported(n: Int): String = if (n == 1) "1 record imported" else "$n records imported"
        const val NEWER_LIBRARY = "This library file was made by a newer Libri. Update Libri, then bring it in."
        fun broughtBack(n: Int): String = if (n == 1) "1 record brought back" else "$n records brought back"
        fun bringBackText(day: String, hasShelf: Boolean): String =
            "This folder holds Libri's backup from $day: places, highlights, bookmarks, reviews, stats and settings.${if (hasShelf) " The books on your shelf stay." else ""}"
        fun exportName(day: String): String = "Libri library $day.json"

        // Support
        const val SUPPORT_TITLE = "Libri is free."
        const val SUPPORT_FACTS = "No ads. No account. No telemetry. Open source."
        const val SUPPORT_ASK = "Support this project."
        const val COFFEE = "Buy me a coffee"
        /** Where each of Support's two keys goes, under it. */
        const val COFFEE_OPENS = "buymeacoffee.com/sadsnake1"
        const val STAR = "Star on GitHub"
        const val STAR_OPENS = "github.com/sadsnake1/libri"
        const val NO_BROWSER = "Nothing on this phone opens web pages."

        // About
        const val LICENSES = "Licenses"
        const val WHATS_NEW = "What's new"
        fun change(words: String): String = "•  $words"
        const val LICENSE_TEXTS = "License texts"
        const val NOTICES = "Third-party notices"
        const val NOTICES_TEXT = "Kotlin, Media3 and the open-source libraries they and ML Kit bring " +
            "(AndroidX, Guava, OkHttp, Okio, Firebase's components and Google's datatransport) under the Apache License 2.0. " +
            "ML Kit and Google Play services under Google's terms. The fonts and icons under their own licenses above. Libri itself is MIT."
        const val NOT_READ = "This text could not be read. Reinstall Libri to bring it back."
        const val PRIVACY = "Privacy"
        const val PRIVACY_STAYS = "Everything stays on your phone."
        const val PRIVACY_STAYS_TEXT = "No account, no ads, no tracking."
        const val PRIVACY_WORDS = "Looking up a word"
        const val PRIVACY_WORDS_TEXT = "Only that word is sent. Settings › Dictionary turns it off."
        const val PRIVACY_TRANSLATE = "Translating"
        const val PRIVACY_TRANSLATE_TEXT = "On your phone. Google’s ML Kit fetches each language once and sends no words."
        const val PRIVACY_LISTEN = "Read and listen"
        const val PRIVACY_LISTEN_TEXT = "Matched on your phone. Nothing is sent."
        const val PRIVACY_FILES = "Sharing"
        const val PRIVACY_FILES_TEXT = "Files leave only when you share them."
        const val PRIVACY_SMALL = "Links open in your browser. Check for updates asks GitHub, only when you tap it."
        const val CHECK_UPDATES = "Check for updates"
        const val CHECKING = "Asking GitHub…"
        const val NEWEST = "You have the newest version."
        fun updateOut(version: String): String = "Libri $version is out."
        const val OPEN_RELEASE = "Open the release page"
        const val UPDATE_UNREAD = "GitHub has no version Libri can read yet."
        const val UPDATE_UNREACHED = "GitHub could not be reached. Try again later."
        fun version(v: String): String = "Version $v"
    }

    /** The Stats tab, Insights, Library, Rate and the break card. Share and Reviews have their own below. */
    object Stats {
        const val BACK = "Back"
        const val UPDATING = "Updating…"
        const val UP_TO_DATE = "Up to date"
        const val REVIEWS = "Reviews"
        const val INSIGHTS = "Insights"
        const val LIBRARY = "Library"
        const val SEE_ALL = "See all"
        const val SEE_MORE = "See more"
        const val SEE_DATA = "See data"
        const val THIS_WEEK = "this week"
        const val THIS_MONTH = "this month"
        const val THIS_YEAR = "this year"
        /** The Insights card's note with all time picked. */
        const val ALL_TIME_NOTE = "all time"
        const val EMPTY_LINE = "Nothing read yet."
        const val NO_BOOK = "A book no longer here"
        /** The Insights card's line under the time: "3 of 7 days". */
        fun daysOf(active: Int, days: Int): String = "$active of $days " + if (days == 1) "day" else "days"
        fun nothingFinished(phrase: String): String = "Nothing finished $phrase yet"
        fun one(n: Int, one: String, many: String): String = if (n == 1) one else many

        // Insights
        const val WEEK = "Week"
        const val MONTH = "Month"
        const val YEAR = "Year"
        /** The period picker's fourth button (the period itself is called "All time" where there is room). */
        const val ALL_PERIOD = "All"
        const val LAST_WEEK = "Last week"
        const val DAYS_ACTIVE = "Days active"
        const val STREAK = "Streak"
        const val BEST_STREAK = "Best streak"
        /** Insights' headline key: reading's and listening's names beside their times. */
        const val READING_KEY = "Reading"
        /** A time of day's time under a minute, in Your rhythm's rows. */
        const val UNDER_A_MINUTE = "<1m"
        const val LISTENING_KEY = "Listening"
        // Over the days with reading or listening in them, not every day.
        const val AVERAGE_DAY = "Average active day"
        const val LONGEST = "Longest sitting"
        const val PAGES_TURNED = "Pages turned"
        const val BOOKS_FINISHED = "Books finished"
        const val RHYTHM = "Your rhythm"
        const val HABITS = "Habits"
        const val MORNING = "Morning"
        const val AFTERNOON = "Afternoon"
        const val EVENING = "Evening"
        const val NIGHT = "Night"
        val PART_WORDS = listOf("in the morning", "in the afternoon", "in the evening", "at night")
        const val LISTENED = "Listened"
        const val NOTHING_THAT_DAY = "Nothing read or heard that day."
        val HOUR_LABELS = listOf("midnight", "6 am", "noon", "6 pm", "")
        fun withReading(days: Int): String = "$days ${if (days == 1) "day" else "days"} with reading"
        /** Insights' headline against the period before, in words: "3h 32 less than last week". */
        fun onPrevious(more: Boolean, time: String, previous: String): String = "$time ${if (more) "more" else "less"} than $previous"
        fun sameAsPrevious(previous: String): String = "As much as $previous"
        /** A week, a month or a year on average, by core's Span name ("week", "month", "year"). */
        fun onAverage(unit: String): String = when (unit) {
            "week" -> "A week on average"
            "month" -> "A month on average"
            else -> "A year on average"
        }
        fun since(day: String): String = "since $day"
        fun best(unit: String): String = if (unit == "month") "Best month" else "Best year"
        /** The rhythm's answer: the weekday with the most, and the time of day (PART_WORDS' place): "Mondays, in the morning". */
        fun bestWhen(weekday: Int, part: Int): String = "${Dates.WEEKDAYS_PLURAL[weekday]}, ${PART_WORDS[part]}"
        /** Your rhythm's note: the time of day with the most (PART_WORDS' place), "Evenings most". */
        fun mostIn(part: Int): String = listOf("Mornings most", "Afternoons most", "Evenings most", "Nights most")[part]
        fun pages(n: Int): String = if (n == 1) "1 page" else "$n pages"
        fun listened(time: String): String = "$time listened"
        fun longestSitting(time: String): String = "longest sitting $time"

        // Library
        const val ON_SHELF = "On your shelves"
        const val STARS = "Stars"
        const val NO_STARS_YET = "No stars yet"
        const val MOST_READ = "Most read authors"
        const val FINISH_ONE = "Finish a book and its author shows here."
        const val FORMATS = "Formats"
        const val AUDIO = "Audio"
        const val COUNTING = "Counting…"
        fun gigabytes(gb: String): String = "$gb GB"
        fun megabytes(mb: Long): String = "$mb MB"
        /** The Formats card's size: "1.2 GB on this device" (the size set bold). */
        fun onDevice(size: String): String = "$size on this device"
        const val SORT = "Sort"
        const val NOTHING_HERE = "Nothing here"
        const val ANY_STARS = "Any ★"
        const val FOUR_UP = "4★ up"
        const val ALL = "All"
        const val NOT_STARTED = "not started"
        const val RATE_FINISHED = "Rate what you finished"
        const val TODAY = "Today"
        const val BEFORE = "Before"
        const val AFTER = "After"
        /** The Library page's line: finished, being read, not started. */
        val STATE_WORDS = listOf("finished", "being read", "not started")
        /** A state with its count: "12 finished" (the count set bold); `state` one of STATE_WORDS. */
        fun stateCount(count: String, state: String): String = "$count $state"
        val SORT_NAMES = listOf("Recent", "Stars", "Title", "Author")
        fun books(n: Int): String = if (n == 1) "book" else "books"
        fun audiobooks(n: Int): String = if (n == 1) "audiobook" else "audiobooks"
        fun authors(n: Int): String = if (n == 1) "author" else "authors"
        fun authorsCount(n: Int): String = if (n == 1) "1 author" else "$n authors"
        fun daysWord(n: Int): String = if (n == 1) "day" else "days"
        fun fromBooks(n: Int): String = "from $n ${books(n)}"
        const val AVERAGE_SCORE = "Average score"
        /** An author in a list by place: "1. Jane Writer". */
        fun ranked(place: Int, name: String): String = "$place. $name"
        fun noStars(n: Int): String = "No stars $n"
        fun finishedTab(n: Int): String = "Finished $n"
        fun readingTab(n: Int): String = "Reading $n"
        fun notYetTab(n: Int): String = "Not yet $n"
        fun finishedDay(day: String): String = "finished $day"
        fun ofCount(i: Int, n: Int): String = "$i/$n"
        fun rated(what: String): String = "$what rated"
        fun authorSaid(place: Int, name: String, n: Int): String = "$place. $name: $n finished"
        fun insightsSaid(period: String, time: String, days: String): String = "Insights, $period: $time. $days"
        fun librarySaid(counts: String): String = "Library, $counts"
        /** The Reviews card, to TalkBack: "Reviews, this year: 12 finished, 4.6 average, 3 this month". */
        fun reviewsSaid(finished: Int, average: String?, month: Int): String =
            "Reviews, this year: $finished finished, ${if (average == null) "no average" else "$average average"}, $month this month"
        fun changePeriod(label: String): String = "$label. Change the period"
        fun rateIt(title: String): String = "$title: rate it"

        // Rate
        const val HALF_HINT = "Tap a star again for a half"
        const val SAVED = "Review saved"
        const val NOT_SAVED = "Not saved. Try again."
        const val YOUR_STARS = "Your stars"
        fun finishedOn(day: String): String = "Finished $day"
        fun readBy(narrator: String): String = "read by $narrator"
        fun count(n: Int, most: Int): String = "$n / $most"
        fun stars(n: Int): String = if (n == 1) "1 star" else "$n stars"

        // Sharing a picture
        const val NO_SHARE = "No app here can take a picture."
        const val NOT_MADE = "The picture could not be made. Try again with fewer books."
    }

    /** Reviews: the finished books and audiobooks, with their stars. */
    object Reviews {
        const val TITLE = "Reviews"
        const val PICK_TITLE = "Pick books"
        const val SEARCH = "Search reviews…"
        const val SEARCH_OPEN = "Search"
        const val SORT = "Sort and filter"
        const val SHARE = "Share"
        const val SHARE_PICK = "Share: pick the books"
        const val ALL = "All"
        const val NONE = "None"
        const val BOOKS = "Books"
        const val AUDIOBOOKS = "Audiobooks"
        const val STOP_PICKING = "Stop picking"
        const val STOP_SELECTING = "Stop selecting"
        const val PICK_SUB = "Tap a book to leave it out"
        const val MAKE_PICTURE = "Make picture"
        const val UNFINISHED = "Unfinished"
        const val DELETE = "Delete"
        const val CANCEL = "Cancel"
        const val NOTHING_MATCHES = "Nothing matches."
        const val UNRATED = "Unrated"
        const val RATE = "Rate"
        const val SHOW_ALL = "Show all"
        const val SORT_BY_STARS = "Sort by stars"
        /** Remove review, in Reviews' selection and by a rating sheet's day: the stars go, the book stays, told apart from Delete, which takes it out of Reviews. */
        const val REMOVE_REVIEW = "Remove review"
        const val REMOVE = "Remove"
        const val REMOVE_ONE = "Remove this review?"
        const val REMOVED_ONE = "Review removed"
        fun removeMany(n: Int): String = "Remove $n reviews?"
        fun removedMany(n: Int): String = "$n reviews removed"
        const val DELETE_ONE = "Delete this review?"
        const val DELETED_ONE = "Review deleted"
        const val DELETE_MANY_WHAT = "They leave Reviews, with their stars and finished day. Those in your library stay there, no longer marked finished."
        fun cannotUndo(what: String): String = "$what This can't be undone."
        fun rateWithout(n: Int): String = if (n == 1) "Rate 1 without stars" else "Rate $n without stars"
        const val NOTHING_FINISHED = "Nothing finished yet."
        fun picked(n: Int): String = "$n picked"
        fun selected(n: Int): String = "$n selected"
        fun deleteMany(n: Int): String = if (n == 1) "Delete 1 review?" else "Delete $n reviews?"
        fun deletedMany(n: Int): String = if (n == 1) "1 review deleted" else "$n reviews deleted"
        fun deleteOneWhat(title: String, gone: Boolean): String =
            "“$title” leaves Reviews, with its stars and finished day. " +
                "${if (gone) "It is no longer in your library either." else "It stays in your library, no longer marked finished."}"
        fun rateIt(title: String): String = "$title: rate it"
    }

    /** The share screen, its pictures, Arrange tiers and a quote as a picture. */
    object Share {
        const val TITLE = "Share"
        const val SHARE = "Share"
        const val SAVE = "Save the picture"
        const val BOOKS = "Books"
        const val RATE = "Rate"
        const val TAKE_OFF = "Take off"
        const val UNDO = "Undo"
        const val DONE = "Done"
        const val ALL = "All"
        const val RATED_ONLY = "Rated only"
        const val NONE = "None"
        const val EMPTY = "Every book is off the picture. Books puts some back."
        const val ADD_TITLE = "Add a title"
        const val TITLE_FIELD = "Title of the picture"
        const val FULL = "The picture, full screen. Tap to close."
        const val NOT_SHARED = "The picture could not be shared. Try again, or save it and share it from your pictures."
        const val NOT_SAVED = "The picture could not be saved. Is the phone's storage full?"
        const val QUOTE_SHOWN = "The quote as it will be shared"
        const val BOARDS = "Boards"
        fun onPicture(n: Int, of: Int): String = "$n of $of"
        /** The books picker's count: "3 of 12 on the picture" (onPicture's part set large). */
        fun countOnPicture(n: Int, of: Int): String = "${onPicture(n, of)} on the picture"
        fun offPicture(title: String): String = "$title is off the picture"
        fun saved(name: String): String = "Saved $name"
        fun booksOn(n: Int): String = "Books: $n on the picture. Pick them"
        fun pickIt(title: String, off: Boolean): String = "$title: ${if (off) "off the picture" else "on the picture"}"
        /** One book's picker: its line, a book's words in it, and the row that opens it. */
        const val PICK_ONE = "Pick the book for the picture"
        fun showIt(title: String, shown: Boolean): String = if (shown) "$title, on the picture" else "$title: put it on the picture"
        fun bookIs(title: String): String = "Book: $title"

        // Words on the pictures.
        fun more(n: Int): String = "+$n"
    }

    /** About › What's new: each release's changes, the latest first. */
    object WhatsNew {
        val RELEASES: List<Pair<String, List<String>>> = listOf(
            "Version 107" to listOf(
                "Improved page sliding.",
                "Improved karaoke.",
            ),
            "Version 106" to listOf(
                "Old audiobook pairs: pair again in one tap for karaoke.",
                "Some fixes.",
            ),
            "Version 105" to listOf(
                "Some fixes.",
            ),
            "Version 104" to listOf(
                "New audiobook pairing engine.",
                "New karaoke feature.",
                "Improved page curl.",
                "Improved performance & memory usage.",
                "Fixes all around.",
            ),
            "Version 103" to listOf(
                "Improved settings.",
                "UI polish.",
            ),
            "Version 102" to listOf(
                "E-ink improvements.",
                "Better drop caps.",
                "Some UI fixes.",
            ),
            "Version 101" to listOf(
                "E-ink mode: whole-page turns, screens that fit.",
                "A faster book engine and first page.",
                "Audiobook pairing: quicker jumps, surer places.",
                "Runs on Android 13 and up.",
                "Polish and fixes all round.",
            ),
            "First public release" to listOf(
                "EPUB, FB2, MOBI, PDF and comics.",
                "Typeset like a printed book, in ink on paper.",
                "Audiobooks with chapters, speed and a sleep timer.",
                "Read and listen: switch at the same place.",
                "No account, no ads, no tracking.",
            ),
        )
    }

    /**
     * Day and month names, Monday and January first. From here, not the phone's language, because every sentence round
     * them is English too.
     */
    object Dates {
        val WEEKDAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        /** "On Mondays": the rhythm card's best day. */
        val WEEKDAYS_PLURAL = listOf("Mondays", "Tuesdays", "Wednesdays", "Thursdays", "Fridays", "Saturdays", "Sundays")
        /** Under a weekday's bar. */
        val WEEKDAY_LETTERS = listOf("M", "T", "W", "T", "F", "S", "S")
        val MONTH_LETTERS = listOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D")
        val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
        val MONTHS_SHORT = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        /** A month as a period's name. */
        fun shortMonthYear(month: Int, year: Int): String = "${MONTHS_SHORT[month]} $year"
        fun monthYear(month: Int, year: Int): String = "${MONTHS[month]} $year"
        /** A day as TalkBack says it in the day picker. */
        fun dayMonthYear(day: Int, month: Int, year: Int): String = "$day ${MONTHS[month]} $year"
        const val PREVIOUS_MONTH = "Previous month"
        const val NEXT_MONTH = "Next month"
        /** A day's sheet. */
        fun day(weekday: Int, day: Int, month: Int): String = "${WEEKDAYS[weekday]} $day ${MONTHS[month]}"
        fun dayOfMonth(day: Int, month: Int): String = "$day ${MONTHS[month]}"
        /** An hour of the day, to TalkBack: "midnight", "9 am", "noon", "6 pm". */
        fun hour(h: Int): String = when {
            h == 0 -> "midnight"
            h == 12 -> "noon"
            h < 12 -> "$h am"
            else -> "${h - 12} pm"
        }
    }

    /** What TalkBack says that the screen does not show in words. */
    object Speak {
        /** A number with nothing in it (a dash on the screen). */
        const val NONE = "none"
        /** A time in words: "1 hour 3 minutes", "42 minutes", "less than a minute". */
        fun duration(ms: Long): String {
            val minutes = ms / 60_000L
            if (minutes < 1) return "less than a minute"
            val h = minutes / 60
            val m = minutes % 60
            val hours = if (h == 1L) "1 hour" else "$h hours"
            val mins = if (m == 1L) "1 minute" else "$m minutes"
            return when { h == 0L -> mins; m == 0L -> hours; else -> "$hours $mins" }
        }
        /** A named number of a card, or a chart's bar, as one line: "Streak: 5 days, best 12 days", "Monday: 42 minutes". */
        fun named(name: String, value: String): String = "$name: $value"
        fun days(n: Int): String = if (n == 1) "1 day" else "$n days"
        fun streak(now: Int, best: Int): String = "${days(now)}, best ${days(best)}"
        fun onDay(value: String, day: String): String = "$value, on $day"
        fun chart(bars: List<String>): String = bars.joinToString("; ")
        /** A time of day's row in Your rhythm: "Morning: 1 hour, 40 minutes reading and 20 minutes listening". */
        fun rhythmRow(name: String, total: String, read: String, listen: String): String = "$name: $total, $read reading and $listen listening"
        /** The weekday bars of Your rhythm: each day's average, and the highest. */
        fun weekdays(bars: List<String>, best: String): String = "${bars.joinToString("; ")}. Most on $best"
        /** A period's total over the comparison: "3 hours 5 minutes. +42 min on last week". */
        fun total(time: String, words: String): String = if (words.isEmpty()) time else "$time. $words"
        /** The best week, month or year: "Best week, the week of 9 Nov 2026: 5 hours". */
        fun best(name: String, at: String, time: String): String = "$name, $at: $time"
        /** The Stars card's average: "Average score: 4.2 stars, from 10 books". */
        fun average(name: String, value: String, from: String): String = "$name: $value stars, $from"
        /** The stars given out of five, as the rating row says them: "3.5 stars of 5". */
        fun ofFive(stars: String): String = "$stars of 5"
        /** A book's stars in the Library list, read with halves: "3.5 stars", "No stars". */
        fun stars(stars: Double): String = when {
            stars <= 0.0 -> "No stars"
            stars == 1.0 -> "1 star"
            stars % 1.0 == 0.0 -> "${stars.toInt()} stars"
            else -> "$stars stars"
        }
        /** A row that is ticked, to TalkBack. */
        const val CHOSEN = "Chosen"
        const val PAGE = "The page"
        /** The page's actions in TalkBack's menu. */
        const val SHOW_MENU = "Show menu"
        const val NEXT_PAGE = "Next page"
        const val OPEN_LINK = "Open link"
        const val PICTURE = "Picture"
        /** The three bars of a color (ColorBars), in their order, and the letter each shows. */
        val COLOR_BARS = listOf("Hue", "Saturation", "Brightness")
        val COLOR_LETTERS = listOf("H", "S", "B")
        /** A color bar's slider: "Paper, Hue". */
        fun colorBar(color: String, bar: String): String = "$color, $bar"
        const val LESS = "Less"
        const val MORE = "More"
        /** A stepper's minus and plus: "Size: less", "Size: more". */
        fun less(name: String): String = "$name: less"
        fun more(name: String): String = "$name: more"
        fun page(number: Int, of: Int): String = if (number >= 0 && of > 0) "Page ${number + 1} of $of" else "Page"
        fun picturePage(number: Int, of: Int): String = if (of > 0) "Page ${number + 1} of $of" else "Page ${number + 1}"
        fun percent(value: Int): String = "$value percent"
    }

    object Errors {
        const val PROTECTED = "This book is locked by its seller and cannot be opened."
        const val DAMAGED = "This file is damaged and could not be opened. Try another copy of the book."
        const val MISSING = "The file is no longer where it was. Add it again from where it is now."
        /** A folder inside one Libri watches, or holding one. */
        fun nestedFolder(watched: String) = "Libri already looks through $watched, which this folder is part of or holds. Its books are on your shelf from there."
        const val NOT_ADDED = "That could not be added. Try again, or add it from another place."
        const val NOT_OPENED_SENT = "That file could not be opened. Add it to the shelf from where it is instead."
        /** A book whose file Android no longer lets Libri read (BookAccess). */
        const val CANNOT_OPEN_BOOK = "Libri cannot open this book"
        fun cannotOpenBook(inFolder: Boolean, folder: String): String =
            "Android no longer lets Libri read its file, or it was moved. " +
                (if (!inFolder) "Choose the file again to go on reading."
                else if (folder.isNotEmpty()) "Choose its folder, $folder, again to go on reading."
                else "Choose its folder again to go on reading.")
        fun bookNotThere(inFolder: Boolean): String = if (inFolder) "Its file is not in that folder" else "That is not its file"
        /** A storage call failed; said once while the app runs. */
        const val NOT_SAVED = "Libri could not save. Is the phone's storage full?"
        /** The library's copy (the backup) could not be written; said once while the app runs. */
        const val BACKUP_NOT_WRITTEN = "The copy of your library could not be written. Is the phone's storage full? Libri tries again at the next change."
        /** For a type Libri does not read (AZW3, CBR, CB7): says so and how to get an EPUB or a CBZ. */
        fun notRead(type: String): String = when (type.lowercase()) {
            "cbr", "cb7" -> "Libri does not read ${type.uppercase()} files. Repack it as a CBZ (a zip of the pictures) to read it here."
            else -> "Libri does not read ${type.uppercase()} files. Convert it to EPUB to read it here."
        }
    }
}

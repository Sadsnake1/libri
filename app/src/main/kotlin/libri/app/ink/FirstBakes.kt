package libri.app.ink

import libri.app.kit.Strings
import libri.app.shell.Timings

/**
 * Where a book's opening spends its ink and paper time (the review of 20 December, 3.6): the first two pages' bakes in
 * their parts (the text drawn, its coverage, the ink rendered; the second page's beside the first's gives the shader's
 * compile) and the paper's (its image tiles, its height, its layers). Armed at each opening; one line in the report's
 * timings once the second page is inked. Any thread.
 */
internal object FirstBakes {
    private var armed = false
    private val pages = ArrayList<String>(2)
    private var paper: String? = null

    @Synchronized fun arm() {
        armed = true
        pages.clear()
        paper = null
    }

    /** A page's bake in its parts, ms (the ink thread). */
    @Synchronized fun page(text: Long, cover: Long, ink: Long) {
        if (!armed) return
        pages += Strings.Settings.bakeParts(text, cover, ink)
        if (pages.size < 2) return
        armed = false
        Timings.note(Strings.Settings.firstBakes(pages, paper))
    }

    /** A paper's bake in its parts, ms (a background thread): the first while armed. */
    @Synchronized fun paper(tiles: Long, height: Long, layers: Long) {
        if (armed && paper == null) paper = Strings.Settings.paperParts(tiles, height, layers)
    }
}

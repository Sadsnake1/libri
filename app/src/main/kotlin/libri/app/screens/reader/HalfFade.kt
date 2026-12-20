package libri.app.screens.reader

/**
 * Day to night or back as one move: the whole window's picture holds over the screen while the new look is made under
 * it, the page's paper and ink included, then fades away over 800 ms, all of it at once (MainActivity.fadeLook).
 * Without a picture the look changes at once.
 */
internal class HalfFade(private val screen: ReaderScreen) {
    fun switchHalf(apply: () -> Unit) {
        screen.host.fadeLook(waitFor = { go -> screen.page.whenLookReady(go) }) {
            if (!screen.closed) apply()
        }
    }
}

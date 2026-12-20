package libri.app.screens.reader

/**
 * Day to night or back as one move: the whole window's picture holds over the screen while the new look is made under
 * it, the page's paper and ink included, then fades away over a second (MainActivity.fadeLook), the bars and an open
 * sheet first, the page after. Without a picture the look changes at once.
 */
internal class HalfFade(private val screen: ReaderScreen) {
    fun switchHalf(apply: () -> Unit) {
        screen.host.fadeLook(waitFor = { go -> screen.page.whenLookReady(go) }, first = { screen.lookBands() }) {
            if (!screen.closed) apply()
        }
    }
}

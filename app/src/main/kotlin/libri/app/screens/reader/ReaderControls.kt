package libri.app.screens.reader

import libri.app.shell.MainActivity
import libri.core.reader.PageDirection
import libri.core.reader.keepsScreenOn

/** Keep-awake, orientation, brightness, and the volume and page keys, as the settings say. */
internal fun ReaderScreen.applyControls() {
    // Under another screen the phone is that one's; coming back asks for all of it again.
    if (!onTop) return
    val s = app.settings
    val sys = app.platform.system
    keepAwake()
    sys.setOrientation(s.orientation)
    sys.setBrightness(s.brightness?.toFloat() ?: -1f)
    // While the voice reads, or is about to, the volume keys are its volume; paused, they turn pages as ever. Like the page
    // keys, they turn none under a selection or a picture.
    sys.volumeKeys(if (s.volumeKeys) { up -> if (listening.sounds || covered) false else { turn(if (up == s.volumeUpForward) 1 else -1); true } } else null)
    host.pageKeys = { k -> pageKey(k) }
}

/** The screen stays on while the voice reads, whatever the setting; paused, as the setting says. */
internal fun ReaderScreen.keepAwake() = app.platform.system.keepScreenOn(listening.sounds || keepsScreenOn(app.settings))

/** This book is the screen shown, not one under the player or a page of Settings. */
internal val ReaderScreen.onTop: Boolean get() = host.screens.all().lastOrNull() === this

/** A selection or a picture is up. */
private val ReaderScreen.covered: Boolean get() = selection.active || pictures.viewer != null

/** A page key turns the page, unless a selection or a picture is up. */
private fun ReaderScreen.pageKey(k: MainActivity.PageKey): Boolean {
    if (covered) return false
    val rtl = app.settings.pageDirection == PageDirection.RTL
    turn(when (k) {
        MainActivity.PageKey.ON -> 1
        MainActivity.PageKey.BACK -> -1
        MainActivity.PageKey.RIGHT -> if (rtl) -1 else 1
        MainActivity.PageKey.LEFT -> if (rtl) 1 else -1
    })
    return true
}

private fun ReaderScreen.turn(direction: Int) {
    hideBars()
    page.turn(direction)
}

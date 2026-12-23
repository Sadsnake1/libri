package libri.app.screens.reader

import libri.app.shell.MainActivity
import libri.core.reader.PageDirection
import libri.core.reader.keepsScreenOn

/** Keep-awake, orientation, brightness, and the volume and page keys, as the settings say. */
internal fun ReaderScreen.applyControls() {
    val s = app.settings
    val sys = app.platform.system
    sys.keepScreenOn(listening.on || keepsScreenOn(s))
    sys.setOrientation(s.orientation)
    sys.setBrightness(s.brightness?.toFloat() ?: -1f)
    // While the voice reads, the volume keys are its volume.
    sys.volumeKeys(if (s.volumeKeys && !listening.on) { up -> turn(if (up == s.volumeUpForward) 1 else -1) } else null)
    host.pageKeys = { k -> pageKey(k) }
}

/** A page key turns the page, unless a selection or a picture is up. */
private fun ReaderScreen.pageKey(k: MainActivity.PageKey): Boolean {
    if (selection.active || pictures.viewer != null) return false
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

package libri.core.platform

/** Small things the phone does for the app. Main thread. */
interface SystemControls {
    /** The system bars: dark icons or light (the navigation strip's may differ), and which are hidden. */
    fun setBars(darkIcons: Boolean, hideNavigation: Boolean, hideStatus: Boolean, darkNavIcons: Boolean = darkIcons)
    fun keepScreenOn(on: Boolean)

    /** The page color the app opens on next time. */
    fun launchColor(argb: Int)

    /** "system", "auto", "portrait" or "landscape". */
    fun setOrientation(mode: String)

    /** 0.01 to 1, or negative for the system's own. */
    fun setBrightness(level: Float)

    /** Opens an http, https or mailto link outside the app. False when nothing could. */
    fun openLink(url: String): Boolean

    /** While a handler is set, the volume keys turn pages; one it answers false to changes the volume. */
    fun volumeKeys(handler: ((up: Boolean) -> Boolean)?)
}

/** Everything that is the phone's, behind small interfaces. */
class Platform(val files: Files, val audio: Audio, val storage: Storage, val system: SystemControls)

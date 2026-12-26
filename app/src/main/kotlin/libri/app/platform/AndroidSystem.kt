package libri.app.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import libri.app.shell.MainActivity
import libri.core.platform.SystemControls

/**
 * The window's bars, brightness, orientation, keep-awake and links out. Main thread; while there is no activity each
 * call does nothing (and [insets] says zero).
 */
class AndroidSystem(private val activity: () -> MainActivity?) : SystemControls {
    /** A hidden bar comes back over the page for a moment on a swipe from its edge, and goes again by itself. */
    override fun setBars(darkIcons: Boolean, hideNavigation: Boolean, hideStatus: Boolean, darkNavIcons: Boolean) {
        val controller = activity()?.window?.insetsController ?: return
        val status = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        val nav = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        controller.setSystemBarsAppearance((if (darkIcons) status else 0) or (if (darkNavIcons) nav else 0), status or nav)
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hideNavigation) controller.hide(WindowInsets.Type.navigationBars()) else controller.show(WindowInsets.Type.navigationBars())
        if (hideStatus) controller.hide(WindowInsets.Type.statusBars()) else controller.show(WindowInsets.Type.statusBars())
    }

    /** A book asks for the screen to stay on (the reader's Keep the screen on, on by default). */
    private var wantAwake = false
    private val handler = Handler(Looper.getMainLooper())
    private val sleep = Runnable { activity()?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    /**
     * The screen stays on while a book is read, but not after [AWAKE_MS] untouched, or a phone put down on an open book
     * would stay lit until the battery runs out. Every touch and key re-arms it ([stillThere]).
     */
    override fun keepScreenOn(on: Boolean) {
        wantAwake = on
        handler.removeCallbacks(sleep)
        if (on) stillThere() else activity()?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** A touch or a key (MainActivity.onUserInteraction): the screen stays on another [AWAKE_MS] while a book wants it. */
    fun stillThere() {
        if (!wantAwake) return
        activity()?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        handler.removeCallbacks(sleep)
        handler.postDelayed(sleep, AWAKE_MS)
    }

    /** Kept for the next start, read by [savedLaunchColor] before the first frame; written only when it changed. */
    override fun launchColor(argb: Int) {
        val prefs = activity()?.getSharedPreferences(LAUNCH_PREFS, Context.MODE_PRIVATE) ?: return
        if (prefs.contains(LAUNCH_COLOR) && prefs.getInt(LAUNCH_COLOR, 0) == argb) return
        prefs.edit().putInt(LAUNCH_COLOR, argb).apply()
    }

    /** As the phone is set ("system"), always with the phone ("auto"), or held upright or sideways, either way up. */
    override fun setOrientation(mode: String) {
        val a = activity() ?: return
        a.requestedOrientation = when (mode) {
            "auto" -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    /**
     * The screen's brightness now, 0 to 1: the app's own while it sets one, else the phone's setting (its 1 to 255 is the
     * window's 0 to 1, as Android maps them).
     */
    fun brightnessNow(): Float {
        val a = activity() ?: return 0.5f
        val own = a.window.attributes.screenBrightness
        if (own >= 0f) return own
        val setting = try {
            Settings.System.getInt(a.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (e: Exception) {
            return 0.5f
        }
        return ((setting - 1) / 254f).coerceIn(0.01f, 1f)
    }

    override fun setBrightness(level: Float) {
        val window = activity()?.window ?: return
        val params = window.attributes
        val next = if (level < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else level.coerceIn(0.01f, 1f)
        if (params.screenBrightness == next) return
        params.screenBrightness = next
        window.attributes = params
    }

    /** A link opened in the phone's browser or mail app (http, https, mailto only); false when nothing opens it. */
    override fun openLink(url: String): Boolean {
        val a = activity() ?: return false
        val uri = try { Uri.parse(url.trim()) } catch (e: Exception) { return false }
        val scheme = uri.scheme?.lowercase()
        if (scheme !in LINK_SCHEMES) return false
        val intent = Intent(Intent.ACTION_VIEW, uri)
        if (scheme != "mailto") intent.addCategory(Intent.CATEGORY_BROWSABLE)
        return try {
            a.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        } catch (e: SecurityException) {
            false
        }
    }

    override fun volumeKeys(handler: ((up: Boolean) -> Boolean)?) {
        activity()?.volumeKeys = handler
    }

    companion object {
        const val LAUNCH_PREFS = "libri-launch"
        const val LAUNCH_COLOR = "color"

        private val LINK_SCHEMES = setOf("http", "https", "mailto")

        /** The page color kept by [launchColor], or null on a fresh install. */
        fun savedLaunchColor(context: Context): Int? {
            val prefs = context.getSharedPreferences(LAUNCH_PREFS, Context.MODE_PRIVATE)
            return if (prefs.contains(LAUNCH_COLOR)) prefs.getInt(LAUNCH_COLOR, 0) else null
        }
    }
}

/**
 * How long the screen stays on untouched while a book is read: long enough for a long page read slowly, short enough
 * that a phone put down soon sleeps. Longer, on purpose, than the most the stats count for one page (Stats.MAX_PAGE_MS).
 */
private const val AWAKE_MS = 10 * 60_000L

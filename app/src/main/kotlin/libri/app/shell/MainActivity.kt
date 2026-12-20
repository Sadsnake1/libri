package libri.app.shell

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import android.window.OnBackInvokedDispatcher
import libri.app.kit.Grain
import libri.app.kit.Label
import libri.app.kit.PageScrollView
import libri.app.kit.Palette
import libri.app.kit.Panel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.noteCard
import libri.app.platform.AndroidSystem
import libri.app.screens.library.LibraryScreen
import libri.core.reader.contrastRatio
import libri.core.reader.isNightHalf
import libri.core.reader.nightLightLevel
import libri.core.reader.nightLightOf
import libri.core.reader.warmthColor
import libri.core.reader.withHalfReset

/**
 * The app's only activity: it owns the window (edge to edge), the stack of screens and the open sheet, and passes on
 * what the system tells it. Rotation and size changes do not restart it (see the manifest): screens lay out again.
 */
class MainActivity : Activity() {
    val app: App get() = application as App
    lateinit var screens: Screens private set
    lateinit var sheets: Sheets private set

    private lateinit var root: FrameLayout
    private var insets = intArrayOf(0, 0, 0, 0)
    private val pickers = HashMap<Int, (Intent?) -> Unit>()
    private var nextPicker = 1
    private var toastView: View? = null
    private var hideToast: (() -> Unit)? = null

    /** What a volume key does while a reading screen asks for it (SystemControls.volumeKeys). */
    var volumeKeys: ((up: Boolean) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Timings.cold?.mark(Strings.Settings.STEP_ACTIVITY)
        Timings.watch(window)
        app.activity = this
        sizedFor = sizesOf(resources.configuration)
        window.setDecorFitsSystemWindows(false)
        // No scrim over the strip and the status bar: by default Android 15 puts a white one over three-button navigation.
        window.isNavigationBarContrastEnforced = false
        window.isStatusBarContrastEnforced = false
        // The page color the app last had, until the settings are read (AndroidSystem.launchColor keeps it).
        window.decorView.setBackgroundColor(AndroidSystem.savedLaunchColor(this) ?: app.palette.surface)
        paintBars()

        // The phone's own brightness again at each opening: a level set by hand in daylight is not kept for the dark.
        app.whenSettings { if (app.settings.brightness != null) app.saveSettings(app.settings.copy(brightness = null)) }

        root = FrameLayout(this)
        // A pixel: Android gives no focus to a view of no size.
        root.addView(keyHolder, FrameLayout.LayoutParams(1, 1))
        root.viewTreeObserver.addOnGlobalFocusChangeListener { _, now -> if (now == null) holdKeys() }
        screenFrame = FrameLayout(this)
        sheetLayer = FrameLayout(this)
        root.addView(screenFrame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(sheetLayer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The night light over everything, sheets too.
        warm = WarmLayer(this)
        root.addView(warm, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        paintNightLight()
        screens = Screens(this, screenFrame)
        sheets = Sheets(this, sheetLayer)

        root.setOnApplyWindowInsetsListener { _, windowInsets ->
            // The bars' room as if they were shown, so the page keeps its size as a reading screen hides and shows them.
            val bars = windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())
            val cut = windowInsets.getInsets(WindowInsets.Type.displayCutout())
            val next = intArrayOf(maxOf(bars.top, cut.top), maxOf(bars.bottom, cut.bottom), maxOf(bars.left, cut.left), maxOf(bars.right, cut.right))
            if (!next.contentEquals(insets)) {
                insets = next
                for (s in screens.all()) sendInsets(s)
                // The docked card keeps clear of the bars and the cutout; its place is asked again at the next layout.
                docked?.let { v -> (v.layoutParams as? FrameLayout.LayoutParams)?.let { p -> dockMargins(p); v.layoutParams = p } }
                dockAsked = null
            }
            // The keyboard's height above Android's strip: the sheets stand on it; the window never moves for it.
            sheets.keyboard(maxOf(0, windowInsets.getInsets(WindowInsets.Type.ime()).bottom - next[1]))
            windowInsets
        }

        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            // Nothing left to close: to the background like Home, so an audiobook keeps playing.
            if (!screens.back()) moveTaskToBack(true)
        }

        screens.push(LibraryScreen())
        // A book sent from another app, once: Recents and a restored process hand over the same intent again.
        val fromHistory = (intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromHistory) intent?.let { handleView(it) }
        // Said before there was a screen to say it on.
        app.takePendingToast()?.let { toast(it) }
        // A pairing left on the window this one replaced (the display or font size changed) is called off, and said.
        app.windowMade?.invoke(this)
        if (savedInstanceState == null) tellUnexpectedEnd()
    }

    /** Libri ended on its own last time (a crash, or frozen): one line saying so, once for each such end, with Report a problem. */
    private fun tellUnexpectedEnd() {
        app.threads.load({ LastExit.read(this); app.crash.untold(LastExit.unexpectedAt) }) { at ->
            if (at <= 0L || isDestroyed) return@load
            // The shelf opens it: the shell names no screen but the shelf.
            toast(Strings.Settings.CLOSED_UNEXPECTEDLY, key = Strings.Settings.REPORT_PROBLEM) {
                (screens.all().firstOrNull() as? LibraryScreen)?.reportProblem()
            }
            app.threads.background { app.crash.toldOf(at) }
        }
    }

    /** The window's safe area (system bars, cutout), in px. */
    fun bottomInset(): Int = insets[1]
    fun topInset(): Int = insets[0]
    fun leftInset(): Int = insets[2]
    fun rightInset(): Int = insets[3]

    fun sendInsets(screen: Screen) {
        screen.onInsets(insets[0], insets[1], insets[2], insets[3])
    }

    private fun paintBars() {
        val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (app.palette.dark) 0 else light, light)
        // No scrim, asked again here: some of Android's own steps set it back.
        window.isNavigationBarContrastEnforced = false
        window.isStatusBarContrastEnforced = false
    }

    /** "Open with Libri", or a tap on the player's notification. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleView(intent)
    }

    /** A book sent from another app: opened to read, not added to the library (LibraryScreen.visitFromIntent). */
    private fun handleView(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW) return
        val uri = intent.data?.toString() ?: return
        (screens.all().firstOrNull() as? LibraryScreen)?.visitFromIntent(uri)
    }

    /** Any touch or key re-arms a book's keep-awake. */
    override fun onUserInteraction() {
        (app.platform.system as? AndroidSystem)?.stillThere()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !::screens.isInitialized) return
        paintBars()
        screens.all().lastOrNull()?.onFocusBack()
    }

    /** The app came to the front: the shelf looks through the folders (LibraryScreen.entered). */
    override fun onStart() {
        super.onStart()
        if (::screens.isInitialized) (screens.all().firstOrNull() as? LibraryScreen)?.entered()
        holdKeys()
    }

    /**
     * With E-ink on, holds the focus while nothing else does. Android gives the first page key after a touch to leaving
     * touch mode, spent on focusing the first field or key it finds (the shelf's search), unless something holds focus:
     * this does, so an e-reader's page button turns the page the first time too. Never drawn, never said.
     */
    private val keyHolder by lazy {
        View(this).apply {
            defaultFocusHighlightEnabled = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    private fun holdKeys() {
        val on = Tokens.still
        keyHolder.isFocusable = on
        keyHolder.isFocusableInTouchMode = on
        if (on && currentFocus == null) keyHolder.requestFocus()
        if (!on && keyHolder.isFocused) keyHolder.clearFocus()
    }

    override fun onPause() {
        super.onPause()
        for (s in screens.all()) s.onPause()
        sheets.open?.onPause()
        // After the screens and the open sheet have saved: the library's copies (App.wentAway).
        app.wentAway()
    }

    override fun onDestroy() {
        if (app.activity === this) app.activity = null
        // The screens close with the activity; one that fails to let go must not keep the others from it.
        if (::screens.isInitialized) for (s in screens.all()) try { s.destroy() } catch (e: Exception) { /* the next is let go all the same */ }
        super.onDestroy()
    }

    /** The display size, font size and bold text the screens' sizes were worked out for. */
    private var sizedFor: Triple<Int, Float, Int>? = null

    private fun sizesOf(c: Configuration) = Triple(c.densityDpi, c.fontScale, c.fontWeightAdjustment)

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // A new display size, font size or bold text makes every worked-out size wrong: the window starts again.
        val now = sizesOf(newConfig)
        val was = sizedFor
        sizedFor = now
        if (was != null && was != now) { recreate(); return }
        repaint()
    }

    private lateinit var warm: WarmLayer

    /** The night light's multiply color now, or null when it is off (a popup lays it over itself: Menu). */
    fun warmColor(): Int? = if (::warm.isInitialized) warm.color else null

    /** The night light as the settings have it for the half on screen, or `level` (0 to 100) while its bar is slid. */
    fun paintNightLight(level: Int? = null) {
        if (!::warm.isInitialized) return
        // It warms a book's page alone: the shelf, Settings, Stats and the player keep their own colors.
        if (!::screens.isInitialized || screens.depth == 0 || !screens.top.ownPaper) {
            warm.color = null
            return
        }
        val light = nightLightOf(app.settings.nightLights, app.palette.dark)
        val shown = level ?: nightLightLevel(light)
        warm.color = warmthColor(shown.toDouble())
    }

    /**
     * The bands of the window that cross over first when the look changes ([fadeLook]): from the window's top to `top`'s
     * foot, and from the highest of `bottom`'s tops to the window's foot, each the window's width; a view not shown gives
     * none.
     */
    fun lookBands(top: View?, bottom: List<View>): List<Rect> {
        val w = window.decorView.width
        val h = window.decorView.height
        val at = IntArray(2)
        val out = ArrayList<Rect>(2)
        var topFoot = 0
        if (top != null && top.isShown && top.height > 0) {
            top.getLocationInWindow(at)
            topFoot = (at[1] + top.height).coerceIn(0, h)
            if (topFoot > 0) out += Rect(0, 0, w, topFoot)
        }
        var high = h
        for (v in bottom) if (v.isShown && v.height > 0) { v.getLocationInWindow(at); high = minOf(high, at[1]) }
        high = maxOf(high, topFoot)
        if (high < h) out += Rect(0, high, w, h)
        return out
    }

    /**
     * A new look with the whole window fading into it: a picture of the window is laid on the decor view's overlay (which
     * takes no touches, above the night light so its tint is in the picture once), `change` sets the new look under it,
     * and the picture fades out over [LOOK_FADE_MS], eased in and out (2026-12-20: "a fade over 1s, top and bottom bars
     * first then the page"): the bands `first` gives (the bars, an open sheet; window px) in the fade's first half and a
     * little, the rest of the window after them. With `waitFor` (a book's page making its new paper and ink) the picture
     * holds until it calls back, [LOOK_WAIT_MS] at most, so nothing shows the new look half made. `change` gets the
     * picture, or null (no copy, a fade still running, or calm): the look then changes at once.
     */
    fun fadeLook(waitFor: ((() -> Unit) -> Unit)? = null, first: () -> List<Rect> = { emptyList() }, change: (shot: Bitmap?) -> Unit) {
        val decor = window.decorView
        val w = decor.width
        val h = decor.height
        if (w <= 0 || h <= 0 || lookFading || Tokens.calm) { change(null); return }
        val shot = try { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) } catch (e: OutOfMemoryError) { null }
        if (shot == null) { change(null); return }
        lookFading = true
        try {
            PixelCopy.request(window, shot, { result ->
                if (isDestroyed || result != PixelCopy.SUCCESS) {
                    lookFading = false
                    change(null)
                    return@request
                }
                val bands = first()
                val picture = LookPicture(shot, bands).apply { setBounds(0, 0, w, h) }
                val banded = bands.isNotEmpty()
                decor.overlay.add(picture)
                change(shot)
                var started = false
                lateinit var timeout: Runnable
                fun start() {
                    if (started) return
                    started = true
                    decor.removeCallbacks(timeout)
                    val fade = ValueAnimator.ofFloat(0f, 1f).setDuration(Tokens.ms(LOOK_FADE_MS))
                    fade.interpolator = LinearInterpolator()
                    val ease = PathInterpolator(0.4f, 0f, 0.2f, 1f)
                    fun gone(t: Float) = Math.round(255 * (1f - ease.getInterpolation(t.coerceIn(0f, 1f))))
                    fade.addUpdateListener {
                        val t = it.animatedFraction
                        if (banded) {
                            picture.bandsAlpha = gone(t / BANDS_PART)
                            picture.restAlpha = gone((t - (1f - REST_PART)) / REST_PART)
                        } else picture.restAlpha = gone(t)
                    }
                    fade.addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            decor.overlay.remove(picture)
                            lookFading = false
                        }
                    })
                    fade.start()
                }
                timeout = Runnable { start() }
                if (waitFor == null) start() else {
                    decor.postDelayed(timeout, LOOK_WAIT_MS)
                    // Started on the next frame after the new look is drawn, so the fade shows it whole.
                    waitFor { decor.postOnAnimation { start() } }
                }
            }, Handler(Looper.getMainLooper()))
        } catch (e: IllegalArgumentException) {
            lookFading = false
            change(null)
        }
    }

    private var lookFading = false

    /** The palette chosen again; every screen repaints when it changed. */
    fun repaint(look: App.Look? = null) = repainted(if (look == null) app.repaint() else app.repaint(look))

    /**
     * A key over everything while the colors in force leave nothing to read (a book's paper and text both set dark: the
     * reader and all over it lost), in black on white whatever the colors, that puts the half read in back as it was.
     * Gone once they read again.
     */
    private var rescue: View? = null

    private fun rescueIfUnreadable() {
        val p = app.palette
        fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)
        val unreadable = contrastRatio(hex(p.ink), hex(p.surface)) < UNREADABLE
        if (!unreadable) {
            rescue?.let { root.removeView(it) }
            rescue = null
            return
        }
        rescue?.let { it.bringToFront(); return }
        val d = resources.displayMetrics.density
        val key = TextView(this).apply {
            text = Strings.Reader.RESET_COLORS
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, Tokens.KEY_TEXT)
            typeface = app.type.ui(600)
            gravity = Gravity.CENTER
            minHeight = Tokens.dp(context, Tokens.TOUCH)
            setPadding(Tokens.dp(context, 20f), 0, Tokens.dp(context, 20f), 0)
            background = GradientDrawable().apply { setColor(Color.WHITE); setStroke((2 * d).toInt(), Color.BLACK) }
            setOnClickListener { resetColors() }
        }
        // Last in the root, over the screens and the sheet open; brought to the front again at each repaint.
        root.addView(key, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        rescue = key
    }

    /** The half read in, its paper and text back as they came. */
    private fun resetColors() {
        val s = app.settings
        app.saveSettings(withHalfReset(s, isNightHalf(s)))
        repaint(app.lookOf(app.settings))
        screens.all().lastOrNull()?.onSettingsChanged()
        // The sheet the colors were set in, its bars too, shows them as they now are.
        sheets.open?.onSettingsChanged()
    }

    /** A book's page colors over everything while its reading screen is in front; null gives the theme's back. */
    fun pageColors(page: Palette?) = repainted(app.repaint(app.look, page))

    private fun repainted(changed: Boolean) {
        paintNightLight()
        holdKeys()
        if (!changed) return
        rescueIfUnreadable()
        // The page color the next start opens on, before anything else can be drawn.
        app.platform.system.launchColor(app.palette.surface)
        window.decorView.setBackgroundColor(app.palette.surface)
        paintBars()
        for (s in screens.all()) {
            s.view?.let { Grain.over(it, app.palette, s.ownPaper) }
            s.onPalette()
        }
        Label.repaintTree(window.decorView)
    }

    /**
     * Volume keys turn pages while a reading screen asks for them (SystemControls.volumeKeys), and page keys while a
     * screen asks for them ([pageKeys]). Neither is taken while a sheet or the drawer is open: the key is Android's then.
     * With E-ink on, page keys turn every list that pages: an open sheet's or drawer's first, else the screen's.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (Tokens.still && pageKeyOf(keyCode, event)?.let { stillPage(it) } == true) {
            takenKey = keyCode
            goWithKey()
            return true
        }
        val keys = volumeKeys
        if (keys != null && sheets.open == null && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            keys(keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            takenKey = keyCode
            if (Tokens.still) goWithKey()
            return true
        }
        val pk = pageKeys
        val which = pageKeyOf(keyCode, event)
        if (pk != null && which != null && sheets.open == null && pk(which)) {
            takenKey = keyCode
            if (Tokens.still) goWithKey()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == takenKey) { takenKey = -1; return true }
        return super.onKeyUp(keyCode, event)
    }

    /**
     * With E-ink on, a page key to the top-most thing that pages: the open sheet's list, else the screen's own pages
     * ([pageKeys]: a book, the shelf), else the screen's list. False gives the key back.
     */
    private fun stillPage(key: PageKey): Boolean {
        val on = key == PageKey.ON || key == PageKey.RIGHT
        sheets.openView?.let { sheet -> return pagedIn(sheet)?.let { it.turn(on); true } ?: false }
        if (pageKeys?.invoke(key) == true) return true
        val list = screens.all().lastOrNull()?.view?.let { pagedIn(it) } ?: return false
        list.turn(on)
        return true
    }

    /** The first list shown in `v` that has more than one page. */
    private fun pagedIn(v: View): PageScrollView? {
        if (!v.isShown) return null
        if (v is PageScrollView && v.pageCount > 1) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) pagedIn(v.getChildAt(i))?.let { return it }
        return null
    }

    /** The key whose press was taken, so its release is taken too. */
    private var takenKey = -1

    /** On or back through the book, or the D-pad's right or left, which a right-to-left book turns the other way. */
    enum class PageKey { ON, BACK, RIGHT, LEFT }

    /**
     * Page keys (an e-reader's buttons, a keyboard's), set by the screen that pages; it answers false to give the key
     * back (a picture or a selection is up).
     */
    var pageKeys: ((PageKey) -> Boolean)? = null

    private fun pageKeyOf(keyCode: Int, event: KeyEvent): PageKey? = when (keyCode) {
        KeyEvent.KEYCODE_PAGE_DOWN -> PageKey.ON
        KeyEvent.KEYCODE_PAGE_UP -> PageKey.BACK
        KeyEvent.KEYCODE_SPACE -> if (event.isShiftPressed) PageKey.BACK else PageKey.ON
        KeyEvent.KEYCODE_DPAD_RIGHT -> PageKey.RIGHT
        KeyEvent.KEYCODE_DPAD_LEFT -> PageKey.LEFT
        else -> null
    }

    @Deprecated("Activity's own; the app takes no AndroidX activity library to replace it")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val done = pickers.remove(requestCode)
        if (done == null) {
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        done(if (resultCode == RESULT_OK) data else null)
    }

    /** `done` gets the picker's answer (null when canceled), on the main thread. */
    fun startPicker(intent: Intent, done: (Intent?) -> Unit) {
        val code = nextPicker++
        pickers[code] = done
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, code)
        } catch (_: Exception) {
            pickers.remove(code)
            done(null)
        }
    }

    /**
     * A short message on a small raised card just under the screens' top bars. `keep`: it stays until the next message
     * (the same message again leaves it as it is); `long`: up to 5 s rather than 3; with `key`, a key beside the words
     * does `onKey` and takes the card away, and it stays as long as a long one. With E-ink on, one not kept stays until
     * the reader's next touch ([goWithNextTouch]), its key working meanwhile.
     */
    fun toast(message: String, keep: Boolean = false, long: Boolean = false, key: String? = null, onKey: () -> Unit = {}) {
        hideToast?.invoke()
        hideToast = null
        val shown = toastView
        if (keep && shown != null && shownToast == message) return
        shownToast = message
        toastView?.let { root.removeView(it) }
        val keyView = if (key == null) null else WideKey(this, key, chevron = false).apply {
            onTap { hideToast?.invoke(); hideToast = null; toastView?.let { root.removeView(it) }; toastView = null; onKey() }
        }
        val view = noteCard(this, message, keyView).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        // Under the tallest of the top bars (the reader's), whichever screen is up.
        params.topMargin = insets[0] + Tokens.dp(this, Tokens.TOP_ROW + Tokens.S3)
        // Under the night light, as everything else is: added on top it would be a cold card on a warm screen.
        root.addView(view, root.indexOfChild(warm).coerceAtLeast(0), params)
        toastView = view
        view.alpha = 0f
        view.animate().alpha(1f).setDuration(Tokens.ms(Tokens.LAMP))
        if (keep) return
        // With E-ink on it does not leave by a clock, a paint the reader did not ask for, but with the next touch.
        if (Tokens.still) {
            goWithNextTouch { if (toastView === view) { root.removeView(view); toastView = null } }
            return
        }
        hideToast = app.threads.later(Tokens.readingTime(this, toastMs(message, long || key != null))) {
            view.animate().alpha(0f).setDuration(Tokens.ms(Tokens.LAMP)).withEndAction {
                root.removeView(view)
                if (toastView === view) toastView = null
            }
        }
    }

    /** How long a toast stays: long enough to read its words. */
    private fun toastMs(message: String, long: Boolean): Long =
        (TOAST_BASE_MS + TOAST_PER_LETTER_MS * message.length).coerceIn(TOAST_LEAST_MS, if (long) TOAST_LONG_MS else TOAST_MOST_MS)

    private var shownToast: String? = null

    /**
     * With E-ink on, a toast and the "Copied" mark leave with the reader's next touch, not by a clock: `gone` runs as that
     * touch ends, after it has done what it would have done, so the two show in one paint. One asked for during a touch
     * waits for the next.
     */
    fun goWithNextTouch(gone: () -> Unit) {
        untilTouch += gone
    }

    /** With E-ink on, a key that turns a page takes what waits for the next touch away too, in the turn's paint. */
    private fun goWithKey() {
        if (untilTouch.isEmpty()) return
        for (i in untilTouch.indices) untilTouch[i]()
        untilTouch.clear()
    }

    /** What leaves with the next touch, and what the touch under way takes away as it ends. */
    private val untilTouch = ArrayList<() -> Unit>()
    private val withThisTouch = ArrayList<() -> Unit>()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && untilTouch.isNotEmpty()) {
            withThisTouch += untilTouch
            untilTouch.clear()
        }
        val taken = super.dispatchTouchEvent(event)
        val ended = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        if (ended && withThisTouch.isNotEmpty()) {
            for (i in withThisTouch.indices) withThisTouch[i]()
            withThisTouch.clear()
        }
        return taken
    }

    /**
     * A card that stays over every screen while a long piece of work goes on (a pairing), under the sheets. Where the
     * screen on top names a place for it (Screen.dockArea) it stands there, short; `form` is told before each placing
     * whether it is short. Null takes it away.
     */
    fun dock(view: View?, form: (short: Boolean) -> Unit = {}) {
        docked?.let { root.removeView(it) }
        root.viewTreeObserver.removeOnGlobalLayoutListener(placing)
        docked = view
        dockForm = form
        dockAsked = null
        dockPlaced = 0
        if (view == null) return
        val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL)
        dockMargins(params)
        root.addView(view, root.indexOfChild(sheetLayer).coerceAtLeast(0), params)
        root.viewTreeObserver.addOnGlobalLayoutListener(placing)
        placeDock()
    }

    private var dockForm: (Boolean) -> Unit = {}

    /** How many times the docked card's place was set since it was docked: a handful is right, hundreds a loop. */
    @Volatile var dockPlaced = 0
        private set

    /** The docked card placed again whenever the window lays itself out. */
    private val placing = ViewTreeObserver.OnGlobalLayoutListener { placeDock() }

    private fun placeDock() {
        val view = docked ?: return
        val area = screens.top.dockArea()?.takeIf { it.isAttachedToWindow && it.width > 0 && it.height > 0 }
        dockForm(area != null)
        dockOver(view, area)
    }

    /** Over the screens; the docked card stands under it. */
    private lateinit var sheetLayer: FrameLayout

    /** The docked card's sides: a margin in from the screen, and clear of the bars and the cutout at either side. */
    private fun dockMargins(params: FrameLayout.LayoutParams) {
        val side = Tokens.dp(this, Tokens.S4)
        params.leftMargin = side + insets[2]
        params.rightMargin = side + insets[3]
    }

    /**
     * The docked card laid over `area`, its box as wide as the area and centered on it; null puts it back in the middle.
     * Set only when the place asked changes (the panel grows the margins it is given, so those are not compared), so a
     * layout pass that calls this asks for no other.
     */
    private fun dockOver(view: View, area: View?) {
        if (docked !== view) return
        val want = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL)
        dockMargins(want)
        if (area != null) {
            var x = 0
            var y = 0
            var v: View = area
            while (v !== root) {
                x += v.left
                y += v.top
                val up = v.parent as? View ?: return
                x -= up.scrollX
                y -= up.scrollY
                v = up
            }
            // Measured as the frame will measure it, its shadow's room round its box included, for the box's height.
            val room = (view as? Panel)?.room ?: 0
            view.measure(View.MeasureSpec.makeMeasureSpec(area.width + 2 * room, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.AT_MOST))
            want.width = area.width
            want.gravity = Gravity.TOP or Gravity.START
            want.leftMargin = x
            want.rightMargin = 0
            // Across the area's middle; or at its foot, inside it, a little above its edge (the player's cover).
            val box = view.measuredHeight - 2 * room
            want.topMargin = if (screens.top.dockAtFoot(area)) y + area.height - box - Tokens.dp(this, Tokens.S3)
            else y + (area.height - box) / 2
        }
        val asked = listOf(want.width, want.gravity, want.leftMargin, want.rightMargin, want.topMargin)
        if (asked == dockAsked) return
        dockAsked = asked
        dockPlaced++
        view.layoutParams = want
    }

    /** The place last asked for the docked card by [dockOver] (width, gravity, margins), before its panel grew them. */
    private var dockAsked: List<Int>? = null

    /** Takes `view` away if it is the docked card still. */
    fun undock(view: View) {
        if (docked === view) dock(null)
    }

    private var docked: View? = null

    /** Whether a card is docked over the screens (a pairing going on). */
    val docking: Boolean get() = docked != null

    /** The frame the screens stand in: kept out of TalkBack's reach while a sheet is open (Sheets). */
    lateinit var screenFrame: FrameLayout
        private set

    private companion object {
        /** Paper and text closer than this (WCAG contrast) leave nothing to read: the reset key shows. */
        const val UNREADABLE = 1.5
        const val TOAST_BASE_MS = 1000L
        const val TOAST_PER_LETTER_MS = 45L
        const val TOAST_LEAST_MS = 1500L
        const val TOAST_MOST_MS = 3000L
        const val TOAST_LONG_MS = 5000L
        /** How long the window takes to fade from its old look into its new one. */
        const val LOOK_FADE_MS = 1000L
        /** Of that fade, the share the bars take, from its start, and the share the rest takes, to its end: they meet a little. */
        private const val BANDS_PART = 0.5f
        private const val REST_PART = 0.6f
        /** How long the window's picture waits at most for the new look under it before fading. */
        const val LOOK_WAIT_MS = 700L
    }
}

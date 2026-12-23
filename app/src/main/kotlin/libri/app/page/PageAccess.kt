package libri.app.page

import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityNodeProvider
import libri.app.kit.Strings

/**
 * TalkBack's view of the self-drawn page: a virtual node per paragraph (PageSource.speakable), in reading order. The page
 * is a scroll container whose scrolling turns it, so continuous reading carries over a turn. Pieces are asked for only
 * while a touch-exploring screen reader is on. Main thread only.
 */
internal class PageAccess(private val view: PageView) : AccessibilityNodeProvider() {
    private var pieces: List<Spoken> = emptyList()
    /** Counts page changes, so a late answer for an earlier page is dropped. */
    private var shownGen = 0
    private var piecesGen = -1
    private var asked = -1
    private var focused = NONE
    private var hovered = NONE
    private val location = IntArray(2)
    private val bounds = Rect()

    private val manager: AccessibilityManager get() = view.context.getSystemService(AccessibilityManager::class.java)
    // Touch exploration only: any accessibility service (a password manager) would make every PDF pan re-extract words.
    private val on: Boolean get() = manager.isEnabled && manager.isTouchExplorationEnabled

    /** The shown page changed (a turn, a new layout): asks for its pieces again and announces a turn. */
    fun pageChanged(turned: Boolean) {
        shownGen++
        if (turned) { focused = NONE; hovered = NONE }
        if (!on) return
        ask()
        if (turned) {
            val label = view.source?.pageLabel().orEmpty()
            if (label.isNotEmpty()) {
                @Suppress("DEPRECATION") // still read by TalkBack, Android 13 to 16; the page's own label also changes with it
                view.announceForAccessibility(label)
            }
            send(HOST, AccessibilityEvent.TYPE_VIEW_SCROLLED)
        }
    }

    private fun ask() {
        val source = view.source ?: return
        if (asked == shownGen || view.width == 0) return
        val gen = shownGen
        asked = gen
        source.speakable(view.width, view.height) { list ->
            if (gen != shownGen) return@speakable
            pieces = list
            piecesGen = gen
            send(HOST, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE)
        }
    }

    override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
        if (virtualViewId == HOST) {
            if (piecesGen != shownGen) ask()
            val info = AccessibilityNodeInfo(view)
            view.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.ScrollView"
            info.contentDescription = view.source?.pageLabel()?.takeIf { it.isNotEmpty() } ?: Strings.Speak.PAGE
            info.isScrollable = true
            val s = view.source
            if (s?.has(1) == true) info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD)
            if (s?.has(-1) == true) info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD)
            named(info)
            if (piecesGen == shownGen) for (i in pieces.indices) info.addChild(view, i)
            return info
        }
        val piece = pieces.getOrNull(virtualViewId) ?: return null
        val info = AccessibilityNodeInfo(view, virtualViewId)
        info.setParent(view)
        info.packageName = view.context.packageName
        info.className = "android.widget.TextView"
        info.text = piece.text.ifEmpty { Strings.Speak.PICTURE }
        info.isVisibleToUser = true
        info.isEnabled = true
        info.isFocusable = false
        info.isScreenReaderFocusable = true
        info.isAccessibilityFocused = focused == virtualViewId
        info.addAction(if (focused == virtualViewId) AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS else AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
        named(info)
        if (piece.link != null) info.addAction(AccessibilityAction(OPEN_LINK, Strings.Speak.OPEN_LINK))
        boundsOf(piece)
        info.setBoundsInScreen(bounds)
        // A node's place in the window is told from Android 14; on 13 a service has its place on the screen.
        if (Build.VERSION.SDK_INT >= 34) {
            val inWindow = Rect(bounds)
            view.rootView.getLocationOnScreen(location)
            inWindow.offset(-location[0], -location[1])
            info.setBoundsInWindow(inWindow)
        }
        return info
    }

    /** What a tap somewhere on the page does, by name, in TalkBack's own menu: a double tap lands in the middle of a paragraph. */
    private fun named(info: AccessibilityNodeInfo) {
        info.addAction(AccessibilityAction(SHOW_MENU, Strings.Speak.SHOW_MENU))
        if (view.source?.has(1) == true) info.addAction(AccessibilityAction(NEXT_PAGE, Strings.Speak.NEXT_PAGE))
    }

    /** A piece's screen bounds, clipped to the view (empty when wholly outside). */
    private fun boundsOf(piece: Spoken) {
        view.getLocationOnScreen(location)
        bounds.set(piece.left.toInt(), piece.top.toInt(), Math.ceil(piece.right.toDouble()).toInt(), Math.ceil(piece.bottom.toDouble()).toInt())
        if (!bounds.intersect(0, 0, view.width, view.height)) bounds.setEmpty()
        bounds.offset(location[0], location[1])
    }

    override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
        when (action) {
            SHOW_MENU -> { view.gestures?.listener?.onMenu(); return true }
            NEXT_PAGE -> return view.turn(1)
            OPEN_LINK -> {
                val at = pieces.getOrNull(virtualViewId)?.link ?: return false
                view.gestures?.listener?.onTap(at.x, at.y)
                return true
            }
        }
        if (virtualViewId == HOST) {
            return when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> view.turn(1)
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> view.turn(-1)
                else -> view.performAccessibilityAction(action, arguments)
            }
        }
        if (virtualViewId !in pieces.indices) return false
        return when (action) {
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                if (focused == virtualViewId) return false
                val before = focused
                focused = virtualViewId
                if (before != NONE) send(before, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                send(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                true
            }
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                if (focused != virtualViewId) return false
                focused = NONE
                send(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                true
            }
            else -> false
        }
    }

    /** Touch exploration: enters the paragraph under the finger and leaves the previous one; true when over a piece. */
    fun hover(event: MotionEvent): Boolean {
        if (!manager.isTouchExplorationEnabled || piecesGen != shownGen) return false
        val at = when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> pieceAt(event.x, event.y)
            else -> NONE
        }
        if (at != hovered) {
            val before = hovered
            hovered = at
            if (at != NONE) send(at, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            if (before != NONE) send(before, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }
        return at != NONE
    }

    private fun pieceAt(x: Float, y: Float): Int {
        for (i in pieces.indices) {
            val p = pieces[i]
            if (x >= p.left && x <= p.right && y >= p.top && y <= p.bottom) return i
        }
        return NONE
    }

    private fun send(virtualViewId: Int, type: Int, change: Int = 0) {
        if (!on) return
        val parent = view.parent ?: return
        val event = AccessibilityEvent(type)
        event.packageName = view.context.packageName
        if (virtualViewId == HOST) {
            view.onInitializeAccessibilityEvent(event)
            event.className = "android.widget.ScrollView"
            event.setSource(view)
        } else {
            val piece = pieces.getOrNull(virtualViewId) ?: return
            event.className = "android.widget.TextView"
            event.text.add(piece.text.ifEmpty { Strings.Speak.PICTURE })
            event.setSource(view, virtualViewId)
        }
        if (change != 0) event.contentChangeTypes = change
        parent.requestSendAccessibilityEvent(view, event)
    }

    private companion object {
        const val HOST = AccessibilityNodeProvider.HOST_VIEW_ID
        const val NONE = Int.MIN_VALUE
        /** Named actions go by a resource's id: the framework's own. */
        const val SHOW_MENU = android.R.id.button1
        const val NEXT_PAGE = android.R.id.button2
        const val OPEN_LINK = android.R.id.button3
    }
}

package libri.app.screens.reader

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.ceil
import libri.app.kit.Chosen
import libri.app.kit.DrawnTargets
import libri.app.kit.HeadLink
import libri.app.kit.Icon
import libri.app.kit.Label
import libri.app.kit.PageCard
import libri.app.kit.Palette
import libri.app.kit.ScrollBox
import libri.app.kit.Strings
import libri.app.kit.Style
import libri.app.kit.Surface
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.blend
import libri.app.kit.libri
import libri.app.kit.lineHeightEm
import libri.app.page.MarkerLines
import libri.app.shared.Lookup
import libri.app.shell.MainActivity
import libri.core.dict.cleanSelection
import libri.core.reader.HIGHLIGHT_COLORS
import libri.core.reader.HighlightLine
import libri.core.reader.HighlightPick
import libri.core.reader.highlightLine
import libri.core.reader.openPick
import libri.core.reader.popupPlace
import libri.core.reader.tapColor
import libri.core.reader.tapHighlight

/**
 * The selection popup and the dictionary card, raised over the page without dimming it. The keys are a slim bar by the
 * words; the card, in its own box (cardBox), shows a word's first meaning or a translation. The bar goes over the words
 * and the card under them past the handles, each on the other side when its own has no room, never past the screen's
 * edges; with room neither way the meaning is cut to fit and scrolls. Children of the reading screen's frame, placed
 * by [anchor].
 */
class SelectionBar(context: Context, text: String, current: String?, private val o: Options) : LinearLayout(context), CardBox {
    class Options(
        /** False when the phone would not take the words. */
        val onCopy: (String) -> Boolean,
        val onSearch: (String) -> Unit,
        val onShare: () -> Unit,
        /** A color for the words, or another for the highlight. */
        val onHighlight: (String) -> Unit,
        /** The highlight's own color tapped: it goes. */
        val onRemove: () -> Unit,
        val onDefine: (String) -> Unit,
        /** Null when Look up words is off. */
        val lookup: Lookup?,
        val language: String,
        val translator: TranslatePanel?,
        /** `dismissed`: closed by Back or a color (the selection goes too); false when a key opened something else. */
        val onClose: (dismissed: Boolean) -> Unit,
        /** The room kept clear at the top and the foot, in px. */
        val safe: () -> IntArray,
        /** Draws the page's paper under a view's area (Style.pageBoxes); null for none. */
        val paper: ((Canvas, View) -> Unit)? = null,
        /** The paired audiobook from the sentence pressed; null where a book cannot be heard. */
        val onListen: (() -> Unit)? = null,
    )

    /** Where the words are on the screen, in view px, and how far the handles reach past them under and over. */
    class Words(val left: Float, val top: Float, val right: Float, val bottom: Float, val under: Float, val over: Float)

    override val cardContext: Context get() = context

    private var text = oneLine(text)
    private var closed = false
    private var words: Words? = null
    private var pick: HighlightPick = openPick(current)
    private val row = Row(context)
    private val card = LinearLayout(context).apply { orientation = VERTICAL; visibility = GONE }
    private val density = resources.displayMetrics.density
    /** The room round the card for its shadow, inside its bounds. */
    private val room = ceil(Surface.margin(LIFT * density)).toInt()
    /** The look-up under way: an answer to an earlier one is dropped. */
    private var lookupId = 0
    /** The words the definition is of, "" while there is none. */
    private var lookedUp = ""
    private var translating = false
    private var translatedText = ""
    private val waitThenLook = Runnable { lookUpNow() }
    private var copied = false
    private val unCopy = Runnable { copied = false; row.invalidate() }
    /** Copies made, so that with E-ink on the touch after one copy takes away its mark and not a later one's. */
    private var copies = 0
    /** How tall the meaning may be, so the card covers neither the words nor a handle; none until it must be cut. */
    private var meaningMost = Int.MAX_VALUE
    private var meaning: ScrollBox? = null

    /** The card's own box, by the words or at the screen's foot; a sibling of the bar that goes when the bar does. */
    private val cardBox: FrameLayout = object : FrameLayout(context) {
        init {
            setWillNotDraw(false)
            isClickable = true
            setPadding(room, room, room, room)
            clipToPadding = false
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeFoot(); position() }
        }

        override fun onDraw(canvas: Canvas) = drawBox(canvas, this)
    }

    private val atFoot: Boolean get() = Style.of(context.libri.palette.dark).dictionaryAtFoot

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
        isClickable = true
        setPadding(room, room, room, room)
        // The keys and More throw their shadows into the card's padding: neither clips them.
        clipToPadding = false
        card.clipChildren = false
        card.clipToPadding = false
        addView(row, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Tokens.dp(context, BAR_H)))
        val m = Tokens.dp(context, PageCard.SIDE)
        card.setPadding(m, Tokens.dp(context, PageCard.TOP), m, Tokens.dp(context, Tokens.S5))
        addView(card, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> position() }
        contentDescription = Strings.Marks.HIGHLIGHT
    }

    /** The selection changed (its handles were let go somewhere else). */
    fun update(next: String) {
        text = oneLine(next)
        lookUpSelection()
    }

    fun anchor(next: Words) {
        words = next
        position()
    }

    /** The bar steps aside while a handle is held. */
    fun stepAside(aside: Boolean) {
        visibility = if (aside) INVISIBLE else VISIBLE
    }

    fun start() = lookUpSelection()

    fun close(dismissed: Boolean = true) {
        if (closed) return
        closed = true
        removeCallbacks(waitThenLook)
        removeCallbacks(unCopy)
        lookupId++
        o.lookup?.cancel()
        o.translator?.cancel()
        (cardBox.parent as? ViewGroup)?.removeView(cardBox)
        (parent as? ViewGroup)?.removeView(this)
        o.onClose(dismissed)
    }

    val isClosed: Boolean get() = closed

    // ---- the card ----

    override fun set(vararg parts: CardPart) {
        if (closed) return
        // The boxed card's top padding is cut; its head row keeps a key's height, for Full entry's tap.
        val boxed = Style.of(context.libri.palette.dark).separators
        val m = Tokens.dp(context, PageCard.SIDE)
        card.setPadding(m, Tokens.dp(context, if (boxed) BOXED_TOP else PageCard.TOP), m, Tokens.dp(context, Tokens.S5))
        card.removeAllViews()
        meaning = null
        meaningMost = Int.MAX_VALUE
        for (p in parts) {
            val lp = LayoutParams(if (p.narrow) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = p.top
            lp.leftMargin = -p.outdent
            card.addView(p.view, lp)
        }
        card.visibility = VISIBLE
        placeCard()
        layOut()
    }

    private fun hideCard() {
        card.removeAllViews()
        meaning = null
        card.visibility = GONE
        placeCard()
        layOut()
    }

    private fun placeCard() {
        val foot = atFoot
        if (card.parent !== cardBox) {
            (card.parent as? ViewGroup)?.removeView(card)
            cardBox.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val frame = parent as? ViewGroup
        if (frame != null && cardBox.parent == null) frame.addView(cardBox, FrameLayout.LayoutParams(cardWidth(), ViewGroup.LayoutParams.WRAP_CONTENT))
        val lp = cardBox.layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            // At the foot across the screen; by the words as wide as a card is, placed by translation from the top left.
            val gravity = if (foot) Gravity.BOTTOM else Gravity.TOP or Gravity.START
            val width = if (foot) ViewGroup.LayoutParams.MATCH_PARENT else cardWidth()
            if (lp.gravity != gravity || lp.width != width) {
                lp.gravity = gravity
                lp.width = width
                if (!foot) { lp.leftMargin = 0; lp.rightMargin = 0; lp.bottomMargin = 0; cardBox.translationY = 0f }
                cardBox.layoutParams = lp
            }
        }
        cardBox.visibility = if (card.visibility == VISIBLE) VISIBLE else GONE
        placeFoot()
    }

    /** The card's width by the words, with its shadow's room: the screen less a margin, 380 dp at most. */
    private fun cardWidth(): Int {
        val screen = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        return minOf(screen - Tokens.dp(context, 24f), Tokens.dp(context, 380f)) + 2 * room
    }

    /** The foot box across the screen above the phone's bar; at the top instead when it would cover the words. */
    private fun placeFoot() {
        if (cardBox.parent == null || !atFoot) return
        val frame = cardBox.parent as? View ?: return
        val safe = o.safe()
        val edge = Tokens.dp(context, EDGE)
        val lp = cardBox.layoutParams as? FrameLayout.LayoutParams ?: return
        val side = edge - room
        val bottom = safe[1] + edge - room
        if (lp.leftMargin != side || lp.rightMargin != side || lp.bottomMargin != bottom) {
            lp.leftMargin = side; lp.rightMargin = side; lp.bottomMargin = bottom
            cardBox.layoutParams = lp
        }
        val h = cardBox.height
        if (h <= 0) { cardBox.translationY = 0f; return }
        val shapeTop = frame.height - bottom - h + room
        val at = words
        val covers = at != null && at.bottom + at.under + Tokens.dpf(context, GAP) > shapeTop
        cardBox.translationY = if (covers) (safe[0] + edge - room) - (frame.height - bottom - h).toFloat() else 0f
    }

    /** The foot box's shape's top and bottom, in the frame's px; null when it is not shown. */
    private fun footShape(): FloatArray? {
        if (!atFoot || cardBox.parent == null || cardBox.visibility != VISIBLE || cardBox.height <= 0) return null
        val t = cardBox.top + cardBox.translationY + room
        return floatArrayOf(t, t + cardBox.height - 2 * room)
    }

    /** A raised box over the page (no light shadow), in the page's paper when the style says. */
    private fun drawBox(canvas: Canvas, v: View) {
        val r = room.toFloat()
        val p = context.libri.palette.overPage
        val w = v.width - 2 * r
        val h = v.height - 2 * r
        Surface.shared.draw(canvas, r, r, w, h, PageCard.CORNER * density, LIFT * density, 1f, p, density)
        val paper = o.paper
        if (paper != null && Style.of(p.dark).pageBoxes) {
            canvas.save()
            Surface.shared.clipInside(canvas, r, r, w, h, PageCard.CORNER * density, PageCard.CORNER * density, p, density)
            paper(canvas, v)
            canvas.restore()
        }
    }

    /** The word and its sound after it; with `entry`, Full entry at the right. */
    private fun defHead(word: String, phonetic: String = "", entry: Boolean = false): View {
        val c = context
        return LinearLayout(c).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Tokens.dp(c, Tokens.TOUCH)
            val w = Label(c, Tokens.TITLE, 600).oneLine().apply { this.text = word }
            w.maxWidth = (resources.displayMetrics.widthPixels * 0.6f).toInt()
            addView(w, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            // A long sound (several pronunciations) drawn a little smaller in a narrow card before it is cut.
            val sound = Label(c, Tokens.SMALL, muted = true).fitOneLine(0.75f).apply { this.text = phonetic }
            addView(sound, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Tokens.dp(c, Tokens.S3) })
            if (entry) {
                val full = HeadLink(c, Strings.Dictionary.FULL_ENTRY).apply {
                    contentDescription = Strings.Dictionary.moreAbout(word)
                    onTap { openEntry(word) }
                }
                addView(full, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = Tokens.dp(c, Tokens.S3) })
            }
        }
    }

    /** The boxed card's meaning: the part of speech small on a line of its own, the meaning under it, scrolling if long. */
    private fun senseBoxed(partOfSpeech: String, sense: CharSequence): Pair<CardPart, ScrollBox> {
        val c = context
        val column = LinearLayout(c).apply { orientation = VERTICAL }
        if (partOfSpeech.isNotEmpty()) {
            column.addView(Label(c, Tokens.TINY, 600, muted = true).apply {
                this.text = partOfSpeech.uppercase()
                letterSpacing = 0.12f
            })
        }
        val label = Label(c, Tokens.SMALL).apply {
            this.text = sense
            lineHeightEm(1.45f)
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = 0
        }
        val scroll = ScrollBox(c) { minOf((resources.displayMetrics.heightPixels * 0.33f).toInt(), meaningMost) }.apply { addView(label) }
        column.addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (partOfSpeech.isNotEmpty()) topMargin = Tokens.dp(c, Tokens.S2)
        })
        return CardPart(column, Tokens.dp(c, 2f)) to scroll
    }

    /** More, under the meaning: a wide key that opens the whole entry. */
    private fun moreKey(word: String): CardPart {
        val key = WideKey(context, Strings.Dictionary.MORE).apply {
            centered = true
            contentDescription = Strings.Dictionary.moreAbout(word)
            onTap { openEntry(word) }
        }
        return CardPart(key, Tokens.dp(context, Tokens.S4))
    }

    /** The part of speech in bold and the first meaning whole; a very long one scrolls in a third of the screen. */
    private fun senseLine(partOfSpeech: String, sense: CharSequence): CardPart {
        val c = context
        val line = SpannableStringBuilder()
        if (partOfSpeech.isNotEmpty()) {
            line.append(partOfSpeech)
            line.setSpan(StyleSpan(Typeface.BOLD), 0, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            line.append("  ")
        }
        line.append(sense)
        val label = Label(c, Tokens.SMALL).apply {
            this.text = line
            lineHeightEm(1.45f)
            // A word of another entry in it (a plural's singular) is tapped through to that entry.
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = 0
        }
        val scroll = ScrollBox(c) { minOf((resources.displayMetrics.heightPixels * 0.33f).toInt(), meaningMost) }.apply { addView(label) }
        return CardPart(scroll, Tokens.dp(c, Tokens.S3))
    }

    private fun note(words: String): CardPart = CardPart(Label(context, Tokens.SMALL, muted = true).apply {
        this.text = words
        lineHeightEm(1.45f)
    }, Tokens.dp(context, Tokens.S3))

    private fun showResult(word: String, result: Lookup.Result) {
        if (closed) return
        when (result) {
            is Lookup.Result.Found -> {
                val sense = EntryText.firstSense(context, result.markup) { other -> openEntry(other) }
                if (sense == null) { hideCard(); return }
                // With the style's separators: Full entry at the head's right, the part of speech small over the meaning.
                if (Style.of(context.libri.palette.dark).separators) {
                    val line = senseBoxed(sense.first, sense.second)
                    set(defHead(result.query, result.phonetic, entry = true).part(), line.first)
                    meaning = line.second
                } else {
                    val line = senseLine(sense.first, sense.second)
                    set(defHead(result.query, result.phonetic).part(), line, moreKey(word))
                    meaning = line.view as ScrollBox
                }
            }
            // Not answered (no connection, a dictionary that cannot be read): why, and More to try again.
            is Lookup.Result.NotFound -> if (result.note != null) set(defHead(result.query).part(), note(result.note), moreKey(word)) else hideCard()
        }
    }

    private fun lookUpNow() {
        val lookup = o.lookup ?: return
        val word = text
        val id = ++lookupId
        lookedUp = word
        set(defHead(cleanSelection(word)).part(), note(Strings.Dictionary.LOOKING_UP))
        lookup.look(word, o.language, { result ->
            if (!closed && id == lookupId) showResult(word, result)
        }) { better ->
            // A fuller answer for the same word, swapped in.
            if (!closed && id == lookupId && better is Lookup.Result.Found) showResult(word, better)
        }
    }

    /** Looks up a word or a few (a longer selection has no definition), or translates again while translating. */
    private fun lookUpSelection() {
        removeCallbacks(waitThenLook)
        if (translating) {
            if (text == translatedText) return
            translatedText = text
            o.translator?.show(text, this)
            return
        }
        if (o.lookup == null || !canDefine(text)) {
            lookupId++
            lookedUp = ""
            if (card.visibility != GONE) hideCard()
            return
        }
        if (text == lookedUp) return
        // The first look-up at once; after a handle moved, when it rests.
        if (lookedUp.isEmpty()) lookUpNow() else postDelayed(waitThenLook, 250)
    }

    private fun startTranslating() {
        val t = o.translator ?: return
        translating = true
        lookupId++
        removeCallbacks(waitThenLook)
        translatedText = text
        row.invalidate()
        t.show(text, this)
    }

    private fun openEntry(word: String) {
        close(false)
        o.onDefine(word)
    }

    // ---- placing ----

    /** The keys' bar, as wide as its cells with the room for the shadow. */
    private fun layOut() {
        val lp = layoutParams ?: return
        val w = Tokens.dp(context, CELL) * SLOTS + 2 * room
        if (lp.width != w) { lp.width = w; layoutParams = lp } else requestLayout()
        cardBox.requestLayout()
    }

    /** Places the bar and the card by the words (see the class); with the card at the foot, the bar alone, clear of it. */
    private fun position() {
        val at = words ?: return
        if (closed) return
        val parentView = parent as? View ?: return
        // The bar's shape, without the room round it for its shadow.
        val w = width - 2 * room
        val h = height - 2 * room
        if (w <= 0 || h <= 0) return
        val gap = Tokens.dpf(context, GAP)
        val edge = Tokens.dpf(context, EDGE)
        val safe = o.safe()
        placeFoot()
        val foot = footShape()
        val footAtTop = foot != null && cardBox.translationY < 0f
        val floor = if (foot != null && !footAtTop) foot[0] - gap else parentView.height - safe[1] - edge
        val ceiling = if (foot != null && footAtTop) foot[1] + gap else safe[0] + edge
        val byWords = !atFoot && cardBox.parent != null && cardBox.visibility == VISIBLE && cardBox.height > 0
        val ch = if (byWords) (cardBox.height - 2 * room).toFloat() else 0f
        val cw = (cardBox.width - 2 * room).toFloat()
        val place = popupPlace(at.left, at.right, at.top - at.over - gap, at.bottom + at.under + gap, w.toFloat(), h.toFloat(), cw, ch,
            ceiling, floor, parentView.width.toFloat(), edge, gap)
        translationX = place.barX - room
        translationY = place.barY - room
        if (!byWords) return
        // With room neither way, the meaning cut to the larger room.
        val m = meaning
        if (place.short > 0f && m != null) {
            val want = maxOf(Tokens.dp(context, 40f), (m.height - place.short).toInt())
            if (want < meaningMost - 1 && want < m.height) {
                meaningMost = want
                post { m.requestLayout() }
            }
        }
        cardBox.translationX = place.cardX - room
        cardBox.translationY = place.cardY - room
    }

    override fun onDraw(canvas: Canvas) = drawBox(canvas, this)

    // ---- the row ----

    /**
     * The keys: copy, search the web, translate, share, highlight (and listen). With the colors up, the first three are
     * the colors, share steps out so the highlighter stays under the finger; a highlight goes with a tap on its own color.
     */
    private inner class Row(context: Context) : View(context) {
        private val icons = arrayOf(Icon.Copy, Icon.Web, Icon.Translate, Icon.Share, Icon.Highlighter, Icon.Listen).map { it.drawable(context, 0, 22f) }
        private val check = Icon.Check.drawable(context, 0, 22f)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private var pressed = -1
        private val swatches = HIGHLIGHT_COLORS.map { highlightColor(it) }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        /** Each key a target of its own to TalkBack, which one node naming all of them would not allow. */
        private val targets = DrawnTargets(this, object : DrawnTargets.Targets {
            override fun count() = cells().size
            override fun label(i: Int): String {
                val cell = cells()[i]
                if (pick.colors && cell < 3) return Strings.Marks.highlightIn(HIGHLIGHT_COLORS[cell])
                return listOf(Strings.Marks.COPY, Strings.Marks.SEARCH_WEB, Strings.Marks.TRANSLATE, Strings.Marks.SHARE, Strings.Marks.HIGHLIGHT,
                    Strings.Sync.LISTEN_FROM_HERE)[cell]
            }
            override fun bounds(i: Int, out: Rect) {
                val cw = width / cells().size
                out.set(i * cw, 0, (i + 1) * cw, height)
            }
            override fun pick(i: Int): Boolean { tap(cells()[i]); return true }
        })

        override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = targets
        override fun dispatchHoverEvent(event: MotionEvent): Boolean = targets.hover(event) || super.dispatchHoverEvent(event)

        private fun cells(): List<Int> = when {
            pick.colors -> COLOR_CELLS
            o.onListen != null -> LISTEN_CELLS
            else -> PLAIN_CELLS
        }

        private fun cellAt(x: Float): Int {
            val shown = cells()
            val i = (x / (width / shown.size.toFloat())).toInt().coerceIn(0, shown.size - 1)
            return shown[i]
        }

        override fun onDraw(canvas: Canvas) {
            val p = context.libri.palette
            val st = Style.of(p.dark)
            val shown = cells()
            val cw = width / shown.size.toFloat()
            val s = Tokens.dp(context, 22f)
            shown.forEachIndexed { i, cell ->
                val l = i * cw
                val colorCell = pick.colors && cell < 3
                val k = Tokens.dpf(context, Tokens.KEY)
                val kx = l + (cw - k) / 2
                val ky = (height - k) / 2f
                val on = (cell == 4 && pick.colors) || (cell == 2 && translating)
                val down = pressed == cell || on
                if (!colorCell) {
                    // Flat cells: framed while on; a press colors nothing, its icon nudges as a key's does.
                    if (st.flatKeys) {
                        if (on) Chosen.box(canvas, l, 0f, cw, height.toFloat(), 0f, p, density)
                    } else Surface.shared.draw(canvas, kx, ky, k, k, k / 2, Tokens.LIFT_KEY * density, if (down) -1f else 1f, p, density)
                }
                val nudge = if (pressed == cell && st.flatKeys) density.toInt() else 0
                val left = (l + (cw - s) / 2).toInt() + nudge
                val top = (height - s) / 2 + nudge
                if (colorCell) {
                    val color = swatchColor(swatches[cell], p)
                    // E-ink by day: the line that tells the color on the page tells it here too.
                    val line = if (Tokens.still && !p.dark) highlightLine(HIGHLIGHT_COLORS[cell]) else null
                    if (st.flatKeys) drawSwatchCell(canvas, l, cw, color, pick.current == HIGHLIGHT_COLORS[cell], line)
                    else drawSwatch(canvas, l + cw / 2, height / 2f, cw, color, pick.current == HIGHLIGHT_COLORS[cell], line)
                    return@forEachIndexed
                }
                val d = if (cell == 0 && copied) check else icons[cell]
                // On a flat cell tinted in the accent the icon stays in the ink.
                d.setTint(if (on && !st.flatKeys) p.accent else p.ink)
                d.setBounds(left, top, left + s, top + s)
                d.draw(canvas)
            }
        }

        /** A highlight's color as its swatch shows it: by night a quarter of the way to the page, so it does not glare. */
        private fun swatchColor(color: Int, p: Palette): Int = if (p.dark) blend(p.surface, color, NIGHT_SWATCH) else color

        /**
         * A highlight color filling its flat cell, the highlight's own framed inside, and its `line` across the middle
         * when given. At the popup's edge it stops short of the outline, so the box keeps its line all round.
         */
        private fun drawSwatchCell(canvas: Canvas, l: Float, cw: Float, color: Int, own: Boolean, line: HighlightLine?) {
            val st = Style.of(context.libri.palette.dark)
            val e = st.outline * density
            val right = l + cw
            fill.color = color
            canvas.drawRect(
                if (l < 1f) l + e else l, e,
                if (right > width - 1f) right - e else right,
                height - e, fill,
            )
            if (line != null) {
                val half = minOf(cw / 2 - Tokens.dpf(context, 12f), Tokens.dpf(context, SWATCH_W) / 2)
                swatchLines.under(canvas, line, l + cw / 2 - half, l + cw / 2 + half, height / 2f + density, context.libri.palette.ink)
            }
            if (own) {
                val p = context.libri.palette
                val i = Tokens.dpf(context, 4f)
                ring.color = if (p.dark) p.surface else p.ink
                ring.strokeWidth = maxOf(e, 2f * density)
                val half = ring.strokeWidth / 2
                canvas.drawRect(l + i + half, i + half, l + cw - i - half, height - i - half, ring)
            }
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val swatchLines by lazy { MarkerLines(density) }

        /** A highlight color as a pill in the middle of its cell, the highlight's own ringed in the accent, its `line` under it. */
        private fun drawSwatch(canvas: Canvas, cx: Float, cy: Float, cellW: Float, color: Int, own: Boolean, line: HighlightLine?) {
            val p = context.libri.palette
            val w = minOf(cellW - Tokens.dpf(context, 14f), Tokens.dpf(context, SWATCH_W))
            val h = Tokens.dpf(context, SWATCH_H)
            val r = h / 2
            if (own) {
                val o = Tokens.dpf(context, 3f)
                fill.color = p.accent
                canvas.drawRoundRect(cx - w / 2 - o, cy - h / 2 - o, cx + w / 2 + o, cy + h / 2 + o, r + o, r + o, fill)
                val i = Tokens.dpf(context, 1.5f)
                fill.color = p.surface
                canvas.drawRoundRect(cx - w / 2 - i, cy - h / 2 - i, cx + w / 2 + i, cy + h / 2 + i, r + i, r + i, fill)
            }
            fill.color = color
            canvas.drawRoundRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, r, r, fill)
            if (line != null) swatchLines.under(canvas, line, cx - w / 2, cx + w / 2, cy + h / 2 + Tokens.dpf(context, 6f), p.ink)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pressed = cellAt(event.x); invalidate() }
                MotionEvent.ACTION_MOVE -> if (pressed >= 0 && (event.y < -height || event.y > height * 2 || cellAt(event.x) != pressed)) { pressed = -1; invalidate() }
                MotionEvent.ACTION_UP -> {
                    val cell = pressed
                    pressed = -1
                    invalidate()
                    if (cell >= 0 && cellAt(event.x) == cell) tap(cell)
                }
                MotionEvent.ACTION_CANCEL -> { pressed = -1; invalidate() }
            }
            return true
        }

        private fun tap(cell: Int) {
            if (pick.colors && cell < 3) { color(HIGHLIGHT_COLORS[cell]); return }
            when (cell) {
                0 -> if (o.onCopy(text)) {
                    copied = true
                    invalidate()
                    removeCallbacks(unCopy)
                    // With E-ink on the mark leaves with the next touch, not by its clock; a later copy's mark is its own.
                    val host = context as? MainActivity
                    if (Tokens.still && host != null) {
                        val mark = ++copies
                        host.goWithNextTouch { if (copies == mark && copied) unCopy.run() }
                    } else postDelayed(unCopy, COPIED_MS)
                }
                1 -> { o.onSearch(text); close(false) }
                2 -> startTranslating()
                3 -> { o.onShare(); close(false) }
                5 -> { o.onListen?.invoke(); close(false) }
                4 -> {
                    pick = tapHighlight(pick)
                    invalidate()
                }
            }
        }

        private fun color(color: String) {
            when (tapColor(pick, color)) {
                "remove" -> { o.onRemove(); close() }
                "change" -> {
                    o.onHighlight(color)
                    pick = pick.copy(current = color)
                    invalidate()
                }
                else -> {
                    // New words highlighted: the reader opens the highlight's own popup in this one's place.
                    o.onHighlight(color)
                    close()
                }
            }
        }
    }

    /** The popup as a frame child, placed by translation from the frame's top left. */
    fun params(): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(Tokens.dp(context, CELL) * SLOTS + 2 * room, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)

    companion object {
        /** A word or a few: what the dictionary can look up. */
        fun canDefine(text: String): Boolean = text.isNotEmpty() && text.length <= 60 && text.split(' ').size <= 3

        fun oneLine(text: String): String = text.replace(SPACES, " ").trim()

        private val SPACES = Regex("\\s+")

        /** The row's keys by their place in Row's icons: the colors up (three colors, the highlighter), with Listen, plain. */
        private val COLOR_CELLS = listOf(0, 1, 2, 4)
        private val LISTEN_CELLS = listOf(0, 1, 2, 3, 4, 5)
        private val PLAIN_CELLS = listOf(0, 1, 2, 3, 4)

        /** A key's cell in the bar, across, and the bar's height, in dp. */
        private const val CELL = 52f
        private const val BAR_H = 48f
        /** A color's pill, at most this wide and this tall, in dp. */
        private const val SWATCH_W = 44f
        private const val SWATCH_H = 26f
        /** How much of a highlight's color its swatch shows by night, the rest the page's. */
        private const val NIGHT_SWATCH = 0.75f
        private const val LIFT = Tokens.LIFT_CARD_OVER
        private const val SLOTS = 5
        private const val GAP = 10f
        private const val EDGE = 12f
        /** The boxed card's top padding, in dp. */
        private const val BOXED_TOP = 6f
        private const val COPIED_MS = 1400L
    }
}

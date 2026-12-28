package libri.app.page

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.Shader
import libri.app.ink.Baker
import libri.app.ink.neverDarkened
import libri.core.reader.FoldCut
import libri.engine.book.Work
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Curl turn: the held edge rolls over towards the spine like lifted paper, showing the page's back (its paper, its
 * text mirrored, faint), a highlight along the bend and soft shadows on the page beneath. Forward the shown page curls off;
 * back the previous one uncurls over it.
 *
 * Geometry: n is the unit direction across the fold towards the lifting edge, m runs along it. A point s = p·n − d0 past
 * the fold wraps a cylinder of radius R: at θ = s/R it is seen at d0 + R sin θ; past θ = π it lies face down at
 * d0 − (s − πR); along m nothing moves. The inner face (θ < π/2) is the front, the outer the back, so the front strip is
 * drawn first. As the map depends on s alone, columns across s carry the picture through the bend exactly. Nothing is
 * allocated per frame. Vertical finger movement tilts the fold (eased, within [MAX_TILT]).
 *
 * The bending picture is a hardware bitmap of the page (Baker), at most one per kept page; it also draws the turning
 * page's flat part ([drawFlat]). Until it comes, the view draws that part live, clipped along the fold ([clip]), and the
 * roll is plain paper.
 */
internal class PageCurl(private val work: Work, private val redraw: () -> Unit) {
    /** +1: the shown page curls away (forward); -1: the previous page uncurls over it (back); 0: no curl. */
    var way = 0
        private set
    /** The finger's (or the animation's) offset from where it came down, in px. */
    var dx = 0f
        private set
    var dy = 0f
        private set
    /** The y the page is held at. */
    var grabY = 0f
        private set

    fun move(way: Int, dx: Float, dy: Float, grabY: Float) {
        this.way = way
        this.dx = dx
        this.dy = dy
        this.grabY = grabY
    }

    fun stop() {
        way = 0
        dx = 0f
        dy = 0f
    }

    /** Where [dx] ends for a finished turn: forward, rolled off past the left edge (d0 = −R); back, flat. */
    fun endDx(way: Int, width: Int): Float {
        val w = width.toFloat()
        val r = radiusFor(w)
        return if (way > 0) -(2f * (w + r) - PI_F * r) - 2f else w + r + 2f
    }

    // ---- the fold, for the frame being drawn (layout) ----

    private var nx = 1f
    private var ny = 0f
    /** The fold line: points p with p·n = d0. */
    private var d0 = 0f
    private var r = 1f
    private var degrees = 0f
    /** The page's corners in the fold's frame: s across, t along. */
    private val cs = FloatArray(4)
    private val ct = FloatArray(4)
    private var sMin = 0f
    private var sMax = 0f
    private var tMin = 0f
    private var tMax = 0f

    /** Works out the fold for the turn as it is now. Called before [clip] and [draw]. */
    fun layout(width: Int, height: Int) {
        val w = width.toFloat()
        val h = height.toFloat()
        r = radiusFor(w)
        // Eased, so a wobble at the start does not swing the fold.
        val phi = atan2(-dy, abs(dx) + TILT_EASE * w).coerceIn(-MAX_TILT, MAX_TILT)
        nx = cos(phi)
        ny = sin(phi)
        degrees = Math.toDegrees(phi.toDouble()).toFloat()
        d0 = if (way > 0) {
            // How far the held point has been pulled across the fold, vertical movement included.
            val pulled = max(0f, -dx * nx - dy * ny)
            w * nx + grabY * ny - held(pulled)
        } else {
            // Back: the roll's outer edge follows the finger in from the left edge.
            dx * nx + (grabY + dy) * ny - r
        }
        corner(0, 0f, 0f)
        corner(1, w, 0f)
        corner(2, w, h)
        corner(3, 0f, h)
        sMin = min(min(cs[0], cs[1]), min(cs[2], cs[3]))
        sMax = max(max(cs[0], cs[1]), max(cs[2], cs[3]))
        tMin = min(min(ct[0], ct[1]), min(ct[2], ct[3]))
        tMax = max(max(ct[0], ct[1]), max(ct[2], ct[3]))
    }

    private fun corner(i: Int, x: Float, y: Float) {
        cs[i] = x * nx + y * ny - d0
        ct[i] = -x * ny + y * nx
    }

    /**
     * How far past the fold the held point is when pulled `pulled`: on the roll u − R sin(u/R) = pulled, solved by
     * bisection (it is monotonic); past the roll, (pulled + πR) / 2.
     */
    private fun held(pulled: Float): Float {
        val bend = PI_F * r
        if (pulled >= bend) return (pulled + bend) / 2f
        var lo = 0f
        var hi = bend
        repeat(24) {
            val mid = (lo + hi) / 2f
            if (mid - r * sin(mid / r) < pulled) lo = mid else hi = mid
        }
        return (lo + hi) / 2f
    }

    /**
     * Clips to before the fold (`before`) or past it. Only while the turning page has no picture ([drawFlat]): a rotated
     * clip makes every draw through it a masked draw and drops frames.
     */
    fun clip(canvas: Canvas, before: Boolean, width: Int, height: Int) {
        val big = 2f * (width + height)
        canvas.rotate(degrees)
        if (before) canvas.clipRect(-big, -big, d0, big) else canvas.clipRect(d0, -big, big, big)
        canvas.rotate(-degrees)
    }

    // ---- the flat part of the turning page ----

    /** The page's rectangle cut along the fold: at most five points, also their own texture coordinates. */
    private val flatPoints = FloatArray(10)
    private val flatPaint = Paint()

    /** Whether the turning page has a picture of its current `stamp`, so [drawFlat] can draw its flat part. */
    fun hasPicture(page: Any, content: Int, stamp: Int, width: Int, height: Int): Boolean = flatPicture(page, content, stamp, width, height) != null

    private fun flatPicture(page: Any, content: Int, stamp: Int, width: Int, height: Int): BitmapShader? {
        val i = indexOf(page)
        if (i < 0 || stamps[i] != stamp) return null
        return pictureFor(page, content, width, height)
    }

    /** Draws the turning page's flat part from its picture, cut along the fold, no clip; nothing with no picture. */
    fun drawFlat(canvas: Canvas, page: Any, content: Int, stamp: Int, width: Int, height: Int, faint: FaintLeaf?) {
        val picture = flatPicture(page, content, stamp, width, height) ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        val n = FoldCut.flat(nx, ny, d0, w, h, flatPoints)
        if (n < 3) return
        flatPaint.shader = faint?.over(picture) ?: picture
        canvas.drawVertices(Canvas.VertexMode.TRIANGLE_FAN, n * 2, flatPoints, 0, flatPoints, 0, null, 0, null, 0, 0, flatPaint)
        flatPaint.shader = null
    }

    // ---- drawing the bend ----

    private val colS = FloatArray(MAX_COLS)
    private var cols = 0
    private var spanLo = 0f
    private var spanHi = 0f
    private val verts = FloatArray(MAX_COLS * 4)
    private val texs = FloatArray(MAX_COLS * 4)
    private val inkColors = IntArray(MAX_COLS * 2)
    private val paperColors = IntArray(MAX_COLS * 2)
    private val grainColors = IntArray(MAX_COLS * 2)
    private val glowColors = IntArray(MAX_COLS * 2)
    private val skirt = FloatArray(MAX_SKIRT * 2)
    private val skirtColors = IntArray(MAX_SKIRT)
    private val outlineX = FloatArray(MAX_COLS * 2)
    private val outlineY = FloatArray(MAX_COLS * 2)
    /** Each outline edge's outward normal. */
    private val edgeNx = FloatArray(MAX_COLS * 2)
    private val edgeNy = FloatArray(MAX_COLS * 2)
    /** Each outline point's distance along it from the roll. */
    private val outlineLen = FloatArray(MAX_COLS * 2)

    private val plain = Paint()
    private val textured = Paint()
    private val band = Paint(Paint.DITHER_FLAG)
    private val bandMatrix = Matrix()
    /** The band gradient made for: 0 none yet, 1 day, 2 night. */
    private var bandFor = 0

    /**
     * Draws the bend and its shadows over the flat parts, the page's back with its paper's `texture`. On a `dark` page the
     * shadow is a faint light. `faint`: what of its front is not read yet; the back shows its text too weakly for that.
     */
    fun draw(canvas: Canvas, page: Any, content: Int, width: Int, height: Int, paper: Int, texture: BitmapShader?, dark: Boolean, faint: FaintLeaf?) {
        if (sMax <= 0f) return
        val from = max(0f, sMin)
        val bend = PI_F * r
        // 0 lying flat, 1 standing up or turned over.
        val lift = min(1f, sMax / (HALF_PI * r))
        // The shadows fade as the page crosses the left edge.
        val shown = ((d0 + r) / r).coerceIn(0f, 1f)
        canvas.save()
        canvas.rotate(degrees)
        drawBand(canvas, lift, shown, dark)
        if (sMax > bend + 0.5f) drawSkirt(canvas, shown, dark)
        // An older still is fine for the bend, but not one on another page color: plain paper until the new still comes.
        val picture = pictureFor(page, content, width, height)?.takeIf { colorOf(page) == paper }
        val frontTo = min(sMax, HALF_PI * r)
        if (frontTo > from + 0.25f) strip(canvas, from, frontTo, false, picture, paper, texture, dark, faint)
        val backFrom = max(from, HALF_PI * r)
        if (sMax > backFrom + 0.25f) strip(canvas, backFrom, sMax, true, picture, paper, texture, dark, null)
        canvas.restore()
    }

    /** The shadow on the page beneath along the roll, fading out past it. */
    private fun drawBand(canvas: Canvas, lift: Float, shown: Float, dark: Boolean) {
        val want = if (dark) 2 else 1
        if (bandFor != want) {
            val c = if (dark) NIGHT_SHADOW else DAY_SHADOW
            val peak = if (dark) NIGHT_BAND else DAY_BAND
            band.shader =
                LinearGradient(0f, 0f, 1f, 0f, intArrayOf(withAlpha(c, peak), withAlpha(c, peak * 0.35f), withAlpha(c, 0f)), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
            bandFor = want
        }
        val standing = r * sin(min(sMax / r, HALF_PI))
        val wide = r * (BAND_MIN + BAND_GROW * lift)
        bandMatrix.setScale(wide, 1f)
        bandMatrix.postTranslate(d0 + standing, 0f)
        band.shader.setLocalMatrix(bandMatrix)
        band.alpha = (255f * shown * (0.4f + 0.6f * lift)).toInt().coerceIn(0, 255)
        canvas.drawRect(d0, tMin - 1f, d0 + standing + wide, tMax + 1f, band)
    }

    /** The soft shadow round the turned-over part (not along the roll, which has the band). */
    private fun drawSkirt(canvas: Canvas, shown: Float, dark: Boolean) {
        val bend = PI_F * r
        columns(bend, sMax, false)
        // An open outline: down the low side from the roll, across the far end, back up the high side.
        var n = 0
        for (i in 0 until cols) {
            if (!span(colS[i])) continue
            outlineX[n] = across(colS[i])
            outlineY[n] = spanLo
            n++
        }
        val low = n
        for (i in cols - 1 downTo 0) {
            if (!span(colS[i])) continue
            outlineX[n] = across(colS[i])
            outlineY[n] = spanHi
            n++
        }
        if (low < 2) return
        var cx = 0f
        var cy = 0f
        for (i in 0 until n) { cx += outlineX[i]; cy += outlineY[i] }
        cx /= n
        cy /= n
        val color = if (dark) NIGHT_SHADOW else DAY_SHADOW
        val strength = (if (dark) NIGHT_SKIRT else DAY_SKIRT) * shown
        val outer = withAlpha(color, 0f)
        val wide = r * SKIRT_WIDE
        // The shadow fades in from the open ends, which would otherwise show as a step.
        outlineLen[0] = 0f
        for (i in 1 until n) outlineLen[i] = outlineLen[i - 1] + hypot(outlineX[i] - outlineX[i - 1], outlineY[i] - outlineY[i - 1])
        val total = outlineLen[n - 1]
        val ease = r * SKIRT_EASE
        // Points pushed out along their edges' mean normal: one strip of non-overlapping quads, no streaks at joints.
        for (i in 0 until n - 1) {
            val ex = outlineX[i + 1] - outlineX[i]
            val ey = outlineY[i + 1] - outlineY[i]
            val len = sqrt(ex * ex + ey * ey)
            if (len < 0.5f) { edgeNx[i] = 0f; edgeNy[i] = 0f; continue }
            var px = ey / len
            var py = -ex / len
            if (px * ((outlineX[i] + outlineX[i + 1]) / 2f - cx) + py * ((outlineY[i] + outlineY[i + 1]) / 2f - cy) < 0f) { px = -px; py = -py }
            edgeNx[i] = px
            edgeNy[i] = py
        }
        var v = 0
        for (i in 0 until n) {
            if (v + 2 > MAX_SKIRT) break
            var mx = (if (i > 0) edgeNx[i - 1] else 0f) + (if (i < n - 1) edgeNx[i] else 0f)
            var my = (if (i > 0) edgeNy[i - 1] else 0f) + (if (i < n - 1) edgeNy[i] else 0f)
            val ml = sqrt(mx * mx + my * my)
            if (ml > 1e-3f) { mx /= ml; my /= ml }
            val k = (min(outlineLen[i], total - outlineLen[i]) / ease).coerceIn(0f, 1f)
            v = vertex(v, outlineX[i], outlineY[i], withAlpha(color, strength * k * k * (3f - 2f * k)))
            v = vertex(v, outlineX[i] + mx * wide, outlineY[i] + my * wide, outer)
        }
        if (v >= 4) canvas.drawVertices(Canvas.VertexMode.TRIANGLE_STRIP, v * 2, skirt, 0, null, 0, skirtColors, 0, null, 0, 0, plain)
    }

    private fun vertex(i: Int, x: Float, y: Float, color: Int): Int {
        skirt[i * 2] = x
        skirt[i * 2 + 1] = y
        skirtColors[i] = color
        return i + 1
    }

    /**
     * One strip of the bend from `from` to `to`: the front (the picture, shaded) or the back (shaded paper with its
     * texture, the picture faintly through it, and the highlight).
     */
    private fun strip(canvas: Canvas, from: Float, to: Float, back: Boolean, picture: BitmapShader?, paper: Int, texture: BitmapShader?, dark: Boolean,
        faint: FaintLeaf?) {
        columns(from, to, true)
        var n = 0
        val bend = PI_F * r
        val inkAlpha = if (!back) 255 else ((if (dark) NIGHT_BACK_INK else DAY_BACK_INK) * 255f).toInt()
        val glowPeak = if (dark) NIGHT_GLOW else DAY_GLOW
        val tint = if (back) (if (dark) 1f else BACK_TINT) else 1f
        // By day the shade warms as it deepens and the gloss is the paper's own color, lighter: gray looks like another sheet.
        val warm = if (dark) 0f else SHADE_WARMTH
        val gloss = if (dark) 0xFFFFFF else lifted(paper, 0.5f)
        for (i in 0 until cols) {
            val s = colS[i]
            if (!span(s)) continue
            val x = across(s)
            val along = d0 + s
            val j = n * 4
            verts[j] = x
            verts[j + 1] = spanLo
            verts[j + 2] = x
            verts[j + 3] = spanHi
            // Texture coordinate: (d0 + s)·n + t·m, with m = (−ny, nx).
            texs[j] = along * nx - spanLo * ny
            texs[j + 1] = along * ny + spanLo * nx
            texs[j + 2] = along * nx - spanHi * ny
            texs[j + 3] = along * ny + spanHi * nx
            val a = s / r
            val light = if (!back) {
                FRONT_AMBIENT + (1f - FRONT_AMBIENT) * cos(min(a, HALF_PI))
            } else if (s >= bend) {
                1f
            } else {
                BACK_AMBIENT + (1f - BACK_AMBIENT) * max(0f, -cos(a))
            }
            val ink = shade(0xFFFFFF, inkAlpha, light * tint, warm)
            inkColors[n * 2] = ink
            inkColors[n * 2 + 1] = ink
            // By night the back is lifted a little, so a black page's back reads as a sheet, not a hole.
            val p = if (back && dark) lifted(shade(paper, 255, light, warm), NIGHT_BACK_LIFT * light) else shade(paper, 255, light * tint, warm)
            paperColors[n * 2] = p
            paperColors[n * 2 + 1] = p
            val grain = shade(0xFFFFFF, 255, light * tint, warm)
            grainColors[n * 2] = grain
            grainColors[n * 2 + 1] = grain
            // The highlight, a little past upright.
            val g = if (back && s < bend) ((a - GLOW_AT) / GLOW_SPREAD).let { k -> glowPeak * exp(-k * k) } else 0f
            val glow = withAlpha(gloss, g)
            glowColors[n * 2] = glow
            glowColors[n * 2 + 1] = glow
            n++
        }
        if (n < 2) return
        val count = n * 4
        val mode = Canvas.VertexMode.TRIANGLE_STRIP
        if (back || picture == null) canvas.drawVertices(mode, count, verts, 0, null, 0, paperColors, 0, null, 0, 0, plain)
        // The front's picture has its paper in it; the back's, faint, does not bring enough of it.
        if (texture != null && (back || picture == null)) through(canvas, texture, count, grainColors)
        if (picture != null) through(canvas, faint?.over(picture) ?: picture, count, inkColors)
        if (back) canvas.drawVertices(mode, count, verts, 0, null, 0, glowColors, 0, null, 0, 0, plain)
    }

    /** Draws `picture` through the strip's mesh, each column in its color. */
    private fun through(canvas: Canvas, picture: Shader, count: Int, colors: IntArray) {
        textured.shader = picture
        canvas.drawVertices(Canvas.VertexMode.TRIANGLE_STRIP, count, verts, 0, texs, 0, colors, 0, null, 0, 0, textured)
        textured.shader = null
    }

    /** The sorted columns from `from` to `to`: both ends, the page's corners between, and with `bend` even angle steps. */
    private fun columns(from: Float, to: Float, bend: Boolean) {
        cols = 0
        add(from)
        add(to)
        val roll = PI_F * r
        if (bend) {
            for (i in 1 until BEND_STEPS) {
                val s = roll * i / BEND_STEPS
                if (s > from && s < to) add(s)
            }
            if (roll > from && roll < to) add(roll)
        }
        for (k in 0..3) if (cs[k] > from && cs[k] < to) add(cs[k])
        // Insertion sort (few), merging those closer than a quarter pixel.
        for (i in 1 until cols) {
            val v = colS[i]
            var j = i - 1
            while (j >= 0 && colS[j] > v) { colS[j + 1] = colS[j]; j-- }
            colS[j + 1] = v
        }
        var kept = 0
        for (i in 0 until cols) {
            if (kept > 0 && colS[i] - colS[kept - 1] < 0.25f) continue
            colS[kept++] = colS[i]
        }
        cols = kept
    }

    private fun add(s: Float) { if (cols < MAX_COLS) colS[cols++] = s }

    /** Where line s crosses the page's edges, into [spanLo]..[spanHi]; false when it misses the page. */
    private fun span(s: Float): Boolean {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (k in 0..3) {
            val b = (k + 1) and 3
            val sa = cs[k]
            val sb = cs[b]
            if (s < min(sa, sb) - EDGE_EPS || s > max(sa, sb) + EDGE_EPS) continue
            if (abs(sb - sa) < 1e-3f) {
                lo = min(lo, min(ct[k], ct[b]))
                hi = max(hi, max(ct[k], ct[b]))
            } else {
                val t = ct[k] + (s - sa) / (sb - sa) * (ct[b] - ct[k])
                lo = min(lo, t)
                hi = max(hi, t)
            }
        }
        spanLo = lo
        spanHi = hi
        return lo <= hi
    }

    /** Where a point s past the fold is seen from straight above. */
    private fun across(s: Float): Float {
        val roll = PI_F * r
        return when {
            s <= 0f -> d0 + s
            s < roll -> d0 + r * sin(s / r)
            else -> d0 - (s - roll)
        }
    }

    // ---- the pictures of the pages ----

    /** Per kept page, by identity: the still last asked for, and the picture that came with its content number. */
    private val keys = arrayOfNulls<Any>(3)
    private val asked = IntArray(3) { NO_STILL }
    private val askedW = IntArray(3)
    private val askedH = IntArray(3)
    private val pictures = arrayOfNulls<Bitmap>(3)
    private val shaders = arrayOfNulls<BitmapShader>(3)
    private val contents = IntArray(3)
    private val stamps = IntArray(3)
    /** The page color each picture was made on. */
    private val colors = IntArray(3)

    private fun colorOf(page: Any): Int { val i = indexOf(page); return if (i < 0) 0 else colors[i] }

    private fun indexOf(page: Any): Int {
        for (i in 0..2) if (keys[i] === page) return i
        for (i in 0..2) if (keys[i] == null) { keys[i] = page; return i }
        return -1
    }

    /** Whether a still of `page` at `stamp` is neither made nor on its way. */
    fun wants(page: Any, stamp: Int, width: Int, height: Int): Boolean {
        val i = indexOf(page)
        return i >= 0 && width > 0 && height > 0 && (asked[i] != stamp || askedW[i] != width || askedH[i] != height)
    }

    /**
     * Makes a still of `page`: `draw` (true when the page was ready) is recorded now on the main thread and baked on the
     * GPU off it. A page not ready is asked again next time.
     */
    fun make(page: Any, stamp: Int, content: Int, color: Int, width: Int, height: Int, draw: (Canvas) -> Boolean) {
        val i = indexOf(page)
        if (i < 0) return
        val node = RenderNode("curl").neverDarkened()
        node.setPosition(0, 0, width, height)
        val c = node.beginRecording(width, height)
        val drawn = try { draw(c) } finally { node.endRecording() }
        if (!drawn) { node.discardDisplayList(); return }
        asked[i] = stamp
        askedW[i] = width
        askedH[i] = height
        // The wanted check runs on the ink thread: a newer still asked for meanwhile leaves this one undrawn.
        Baker.bake(work, node, width, height, { asked[i] == stamp && keys[i] === page }) { picture ->
            // A failed still is not asked again.
            if (picture == null || asked[i] != stamp || keys[i] !== page) return@bake
            pictures[i] = picture
            shaders[i] = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
            contents[i] = content
            stamps[i] = stamp
            colors[i] = color
            redraw()
        }
    }

    /** The picture of `page` showing `content`; null when there is none yet. */
    private fun pictureFor(page: Any, content: Int, width: Int, height: Int): BitmapShader? {
        val i = indexOf(page)
        if (i < 0 || contents[i] != content) return null
        val b = pictures[i] ?: return null
        return if (b.width == width && b.height == height) shaders[i] else null
    }

    fun drop(page: Any) {
        val i = indexOf(page)
        if (i < 0) return
        pictures[i] = null
        shaders[i] = null
        asked[i] = NO_STILL
    }

    /** Whether any picture is held or asked for. */
    val holding: Boolean get() = pictures[0] != null || pictures[1] != null || pictures[2] != null || asked.any { it != NO_STILL }

    fun release() {
        for (i in 0..2) {
            pictures[i] = null
            shaders[i] = null
            asked[i] = NO_STILL
        }
    }

    /** `color` at `v` of its light, its red darkening less and its blue more by a share `warm`. */
    private fun shade(color: Int, alpha: Int, v: Float, warm: Float): Int {
        val lost = 1f - v.coerceIn(0f, 1f)
        fun channel(shift: Int, share: Float) = ((color shr shift and 0xFF) * (1f - lost * share).coerceIn(0f, 1f)).toInt()
        return (alpha shl 24) or (channel(16, 1f - warm) shl 16) or (channel(8, 1f) shl 8) or channel(0, 1f + warm)
    }

    /** `color` taken a share `k` of the way to white. */
    private fun lifted(color: Int, k: Float): Int {
        val t = k.coerceIn(0f, 1f)
        val red = color shr 16 and 0xFF
        val green = color shr 8 and 0xFF
        val blue = color and 0xFF
        return (0xFF shl 24) or ((red + (255 - red) * t).toInt() shl 16) or ((green + (255 - green) * t).toInt() shl 8) or (blue + (255 - blue) * t).toInt()
    }

    private fun withAlpha(rgb: Int, alpha: Float): Int = ((alpha.coerceIn(0f, 1f) * 255f).toInt() shl 24) or (rgb and 0xFFFFFF)

    companion object {
        private const val NO_STILL = Int.MIN_VALUE
        private const val PI_F = Math.PI.toFloat()
        private const val HALF_PI = PI_F / 2f

        /** The roll's radius as a share of the page's width. */
        private const val RADIUS_SHARE = 0.13f
        fun radiusFor(width: Float): Float = max(24f, width * RADIUS_SHARE)

        /** The fold's tilt: eased by this share of the width, capped at this angle (radians). */
        private const val TILT_EASE = 0.2f
        private const val MAX_TILT = 0.85f

        /** Columns on the roll over half a turn; most columns a strip has; most points of the skirt. */
        private const val BEND_STEPS = 24
        private const val MAX_COLS = 48
        private const val MAX_SKIRT = 192
        private const val EDGE_EPS = 0.01f

        /** Lightness of the inner and outer face at their darkest; the back a little darker by day; how much its shade warms. */
        private const val FRONT_AMBIENT = 0.58f
        private const val BACK_AMBIENT = 0.66f
        private const val BACK_TINT = 0.96f
        private const val SHADE_WARMTH = 0.18f
        /** How strongly the text shows through on the back; more by night, or a black page's back turns too dark. */
        private const val DAY_BACK_INK = 0.1f
        private const val NIGHT_BACK_INK = 0.17f
        /** How far towards white a night page's back is lifted at its most lit. */
        private const val NIGHT_BACK_LIFT = 0.07f
        /** The highlight along the bend: angle, spread and strength (a black page has little gloss). */
        private const val GLOW_AT = 0.74f * PI_F
        private const val GLOW_SPREAD = 0.13f * PI_F
        private const val DAY_GLOW = 0.42f
        private const val NIGHT_GLOW = 0.1f

        /** The shadow past the roll: color, strength at the roll, and width (a share of the radius, growing with lift). */
        private const val DAY_SHADOW = 0x000000
        private const val NIGHT_SHADOW = 0xFFFFFF
        private const val DAY_BAND = 0.34f
        private const val NIGHT_BAND = 0.05f
        private const val BAND_MIN = 0.25f
        private const val BAND_GROW = 0.75f
        /** The shadow round the turned-over part: strength and width. */
        private const val DAY_SKIRT = 0.16f
        private const val NIGHT_SKIRT = 0.035f
        private const val SKIRT_WIDE = 0.32f
        /** Distance along the outline (a share of the radius) over which the skirt fades in. */
        private const val SKIRT_EASE = 1.6f
    }
}

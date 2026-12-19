package libri.app.screens.player

import android.graphics.Canvas
import android.graphics.Paint
import libri.core.game.AIR_FACE
import libri.core.game.BookRect
import libri.core.game.GLYPHS
import libri.core.game.GRAVITY
import libri.core.game.GROUND
import libri.core.game.Game
import libri.core.game.GamePhase
import libri.core.game.HIT_FREEZE
import libri.core.game.JUMP_V0
import libri.core.game.LIBRI
import libri.core.game.LIBRI_FRAMES
import libri.core.game.LibriFrame
import libri.core.game.SHELF
import libri.core.game.Tone
import libri.core.game.fallAt
import libri.core.game.frameOf
import libri.core.game.scoreOf
import libri.core.game.speedAt
import kotlin.math.max
import kotlin.math.min

/*
 * Run Libri Run on its canvas: paints what core's RunLibriRun.kt says and keeps nothing itself. Every edge is on a whole
 * device pixel, so the pixels stay square and sharp: one Paint with no antialiasing, rectangles only. A book's details are
 * rounded from the book's own place, so they keep still as it moves; a piece (a tape, a disc, a player) is drawn the same
 * way, from the rectangles core worked out once when it was dealt, its round shapes already rows of rectangles. `calm`
 * (the phone's animations off) turns off the rock back and the fall. It runs every frame, so it allocates nothing.
 */

/** The theme's colors: ink, paper (a step lighter than the page by day, darker by night), and the books' gray and page lines. */
data class RunLook(val ink: Int, val paper: Int, val gray: Int, val line: Int)

/** How long ago, in s, the three fading squares behind a jumping Libri were where they are drawn. */
private val TRAIL_AGO = doubleArrayOf(0.05, 0.1, 0.15)

/** GLYPHS as on-off cells, by character code (the game writes only ASCII). */
private val GLYPH_CELLS: Array<BooleanArray?> = arrayOfNulls<BooleanArray>(128).also { table ->
    for ((ch, cells) in GLYPHS) if (ch.code < 128) table[ch.code] = BooleanArray(25) { cells[it] == '#' }
}

class GamePaint {
    private val fill = Paint()

    // Set at the top of each paint, read by rect.
    private var u = 1
    private var shake = 0
    private var top = 0
    private var viewWidth = 0

    private val digits = StringBuilder(12)
    private val bestLine = StringBuilder(16)
    private val words = arrayOf(StringBuilder(16), StringBuilder(16), StringBuilder(16))
    private val wordSizes = DoubleArray(3)

    private fun rect(canvas: Canvas, x: Double, y: Double, w: Double, h: Double, color: Int, alpha: Double = 1.0) {
        if (alpha <= 0) return
        val x0 = Math.round((x + shake) * u).toInt()
        val y0 = top + Math.round(y * u).toInt()
        val x1 = Math.round((x + shake + w) * u).toInt()
        val y1 = top + Math.round((y + h) * u).toInt()
        if (x1 <= 0 || x0 >= viewWidth) return
        val a = (min(1.0, alpha) * 255 + 0.5).toInt()
        fill.color = (color and 0x00FFFFFF) or (a shl 24)
        canvas.drawRect(x0.toFloat(), y0.toFloat(), (x0 + max(1, x1 - x0)).toFloat(), (y0 + max(1, y1 - y0)).toFloat(), fill)
    }

    /** One of a book's rectangles, its edges rounded from the book's top left at device pixel (ox, oy). */
    private fun bookRect(canvas: Canvas, ox: Int, oy: Int, r: BookRect, color: Int) {
        val x0 = ox + Math.round(r.x * u).toInt()
        val x1 = ox + Math.round((r.x + r.w) * u).toInt()
        if (x1 <= 0 || x0 >= viewWidth) return
        val y0 = oy + Math.round(r.y * u).toInt()
        val y1 = oy + Math.round((r.y + r.h) * u).toInt()
        fill.color = color or (0xFF shl 24)
        canvas.drawRect(x0.toFloat(), y0.toFloat(), (x0 + max(1, x1 - x0)).toFloat(), (y0 + max(1, y1 - y0)).toFloat(), fill)
    }

    /** Words in the game's letters, `size` units to a letter's pixel; `right` is where they end. */
    private fun write(canvas: Canvas, text: CharSequence, right: Double, y: Double, size: Double, color: Int, alpha: Double = 1.0) {
        var x = right - (text.length * 6 - 1) * size
        for (k in 0 until text.length) {
            val code = text[k].code
            val cells = if (code < 128) GLYPH_CELLS[code] else null
            if (cells != null) {
                for (i in 0 until 25) if (cells[i]) rect(canvas, x + (i % 5) * size, y + (i / 5) * size, size, size, color, alpha)
            }
            x += 6 * size
        }
    }

    /** `n` zero-padded to four digits; more digits as it grows past them. */
    private fun appendPadded(to: StringBuilder, n: Int) {
        var places = 1
        var m = n
        while (m >= 10) {
            m /= 10
            places++
        }
        for (i in places until 4) to.append('0')
        to.append(n)
    }

    private fun tone(t: Int, look: RunLook): Int = when (t) {
        Tone.INK -> look.ink
        Tone.GRAY -> look.gray
        Tone.LINE -> look.line
        else -> look.paper
    }

    /**
     * The game on a canvas `width` by `height` device pixels, a whole `unit` of them to a unit so every drawn pixel is the
     * same size. The shelf's foot stands on the canvas's foot, or [room] px above it (a docked card's place); the score and
     * the panels stand from the canvas's top.
     */
    fun paintRunLibriRun(canvas: Canvas, game: Game, look: RunLook, unit: Int, width: Int, height: Int, calm: Boolean, room: Int) {
        u = unit
        viewWidth = width
        val over = game.phase == GamePhase.OVER
        val running = game.phase == GamePhase.RUNNING
        // A hit rocks the picture back a unit for an instant.
        shake = if (over && !calm && game.since < 0.12) -1 else 0
        top = height - room - Math.round((GROUND + SHELF) * u).toInt()
        val fieldW = width.toDouble() / u
        val score = scoreOf(game)
        val speed = speedAt(score)

        fill.color = look.paper
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)

        // The books, from the field's left edge on the run.
        val camera = game.x - LIBRI.x
        val books = game.way.books
        for (i in 0 until books.size) {
            val b = books[i]
            val sx = b.x - camera
            if (sx > fieldW + 6 || sx + b.w < -6) continue
            val ox = Math.round((sx + shake) * u).toInt()
            val oy = top + (GROUND - b.height) * u
            val rects = b.rects
            for (r in rects) bookRect(canvas, ox, oy, r, tone(r.tone, look))
        }
        rect(canvas, -1.0, GROUND.toDouble(), fieldW + 2, SHELF, look.ink)

        val lx = LIBRI.x.toDouble()
        // After a hit, the hop and the fall, unless calm.
        val feet = GROUND - game.feet + (if (over && !calm) fallAt(game.since) else 0.0)
        val jumping = running && !game.grounded && game.jumping
        if (jumping) {
            // Fading squares where the body just was, along the arc.
            for (i in 0 until 3) {
                val ago = TRAIL_AGO[i]
                val t = game.air - ago
                if (t < 0) continue
                val then = game.airFrom + JUMP_V0 * t - GRAVITY * t * t / 2
                val size = 2 - i * 0.5
                rect(canvas, lx + 5 - speed * ago * 0.6 - size / 2, GROUND - then - 4.5 - size / 2, size, size, look.ink, 0.3 - i * 0.09)
            }
            // A small puff where he took off.
            if (game.air < 0.14) {
                val q = game.air / 0.14
                rect(canvas, lx + 2 - q * 2, GROUND - game.airFrom - 1, 1.0, 0.5, look.ink, 0.45 * (1 - q))
                rect(canvas, lx + 6 - q * 3, GROUND - game.airFrom - 0.5, 1.0, 0.5, look.ink, 0.35 * (1 - q))
            }
        }
        // Dust at the feet for a moment after landing from a drop; wider after a big one.
        if (running && game.grounded && game.landed < 0.22) {
            val q = game.landed / 0.22
            val m = if (game.bigDrop) 2 else 1
            rect(canvas, lx + 1 - q * 3 * m, feet - 1 - q, 1.0, 0.5, look.ink, 0.5 * (1 - q))
            rect(canvas, lx + 8 + q * 3 * m, feet - 1 - q, 1.0, 0.5, look.ink, 0.5 * (1 - q))
            if (m > 1) {
                rect(canvas, lx - 1 - q * 5, feet - 0.5, 1.5, 0.5, look.ink, 0.4 * (1 - q))
                rect(canvas, lx + 9.5 + q * 5, feet - 0.5, 1.5, 0.5, look.ink, 0.4 * (1 - q))
            }
        }
        paintLibri(canvas, game, look, lx, feet, over, running)

        // The score and the panels from the canvas's top, held still.
        top = 0
        shake = 0
        val right = fieldW - 4
        digits.setLength(0)
        appendPadded(digits, score)
        write(canvas, digits, right, 4.0, 1.5, look.ink)
        bestLine.setLength(0)
        bestLine.append("BEST ")
        appendPadded(bestLine, game.best)
        write(canvas, bestLine, right, 14.0, 0.75, look.ink, 0.55)

        // The words at the start, and at the end once the picture has held still; over Libri if he is still in view.
        var count = 0
        for (w in words) w.setLength(0)
        if (game.phase == GamePhase.READY) {
            words[0].append("RUN LIBRI RUN"); wordSizes[0] = 1.25
            words[1].append("TAP TO START"); wordSizes[1] = 0.75
            count = 2
        } else if (over && game.since >= HIT_FREEZE) {
            if (game.newBest) {
                words[0].append("NEW BEST"); wordSizes[0] = 1.5
                words[1].append("SCORE ").append(score); wordSizes[1] = 0.75
            } else {
                words[0].append("SCORE ").append(score); wordSizes[0] = 1.5
                words[1].append("BEST ").append(game.best); wordSizes[1] = 0.75
            }
            words[2].append("TAP TO RUN"); wordSizes[2] = 0.75
            count = 3
        }
        if (count > 0) {
            val boxW = 110.0
            var boxH = 7.0
            for (i in 0 until count) boxH += 5 * wordSizes[i] + 5
            val x = (fieldW - boxW) / 2
            val y = 26.0
            rect(canvas, x - 1.5, y - 1.5, boxW + 3, boxH + 3, look.ink)
            rect(canvas, x, y, boxW, boxH, look.paper)
            var ty = y + 6
            for (i in 0 until count) {
                val text = words[i]
                val size = wordSizes[i]
                write(canvas, text, x + boxW / 2 + ((text.length * 6 - 1) * size) / 2, ty, size, look.ink)
                ty += 5 * size + 5
            }
        }
    }

    /**
     * Libri, his feet at `feet` units down the field: a pixel taller as he leaves a top, a pixel shorter as he lands. In
     * the air the body is all ink with the Support page's face over it; on a top his eyes blink now and then.
     */
    private fun paintLibri(canvas: Canvas, game: Game, look: RunLook, lx: Double, feet: Double, over: Boolean, running: Boolean) {
        // On a hit the mouth opens after the rock back, not with it.
        val frame = if (over && game.since < 0.12) LibriFrame.RUN1 else frameOf(game)
        val base = LIBRI_FRAMES.getValue(frame)
        val leaving = running && !game.grounded && game.jumping && game.air < 0.07
        val landing = running && game.grounded && game.landed < 0.08
        val rowCount = base.size + (if (leaving) 1 else if (landing) -1 else 0)
        val eyeRow = 2 + (rowCount - base.size)
        val blink = !over && game.clock % 3.2 < 0.12
        val inAir = frame == LibriFrame.JUMP
        for (r in 0 until rowCount) {
            val row = base[if (r == 0) 0 else if (leaving) r - 1 else if (landing) r + 1 else r]
            for (c in 0 until row.length) {
                val pixel = row[c]
                if (pixel == '.') continue
                val x = lx + c
                val y = feet - rowCount + r
                if (inAir) {
                    rect(canvas, x, y, 1.0, 1.0, look.ink)
                    continue
                }
                val eye = pixel == 'o' && r == eyeRow
                rect(canvas, x, y, 1.0, 1.0, if (pixel == 'o' && !(eye && blink)) look.paper else look.ink)
                if (pixel == '_') rect(canvas, x, y + 0.3, 1.0, 0.4, look.paper)
            }
        }
        if (inAir) for (f in AIR_FACE) rect(canvas, lx + f[0], feet - LIBRI.h + f[1], f[2], f[3], look.paper)
    }
}

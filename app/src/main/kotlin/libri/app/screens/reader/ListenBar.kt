package libri.app.screens.reader

import android.content.Context
import android.graphics.Canvas
import libri.app.kit.FootPill
import libri.app.kit.Icon
import libri.app.kit.Key
import libri.app.kit.Palette
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.textPaint
import libri.app.screens.player.PlayerScreen

/** The mini player, in the reading bar's place while listening in the book: speed, a sentence back, pause or play, a sentence on, close. */
class ListenBar(context: Context) {
    interface Actions {
        /** A sentence back (-1) or on (1). */
        fun step(way: Int)
        fun playPause()
        fun speed()
        fun close()
    }

    var actions: Actions? = null
    private var playing = true
    private val back = key(context, Icon.CornerLeft, Strings.Listening.BACK) { it.step(-1) }
    private val play = key(context, Icon.Pause, Strings.Listening.PAUSE) { it.playPause() }.apply { solid = true }
    private val ahead = key(context, Icon.CornerRight, Strings.Listening.ON) { it.step(1) }
    private val speed = SpeedKey(context).apply { cornerDp = 12f; onTap { actions?.speed() } }
    private val close = key(context, Icon.Close, Strings.Listening.STOP) { it.close() }

    val pill = FootPill(context).apply { tools(listOf(speed, back, play, ahead, close)); frame = true }

    fun show(playing: Boolean, speed: Float) {
        if (playing != this.playing) {
            this.playing = playing
            play.icon = if (playing) Icon.Pause else Icon.Play
            play.contentDescription = if (playing) Strings.Listening.PAUSE else Strings.Listening.PLAY
        }
        this.speed.words = PlayerScreen.speedLabel(speed)
    }

    private fun key(context: Context, icon: Icon, said: String, act: (Actions) -> Unit) =
        Key(context, icon, said, Tokens.KEY_PILL).apply { onTap { actions?.let(act) } }

    /** A key of the bar with the speed in place of an icon. */
    private class SpeedKey(context: Context) : Key(context, Icon.Plus, Strings.Listening.SPEED, Tokens.KEY_PILL) {
        private val paint = textPaint(context, Tokens.SMALL, 600).apply { fontFeatureSettings = "'tnum'" }
        var words = "1×"
            set(value) {
                if (field == value) return
                field = value
                contentDescription = Strings.Player.toolSaid(Strings.Listening.SPEED, value)
                invalidate()
            }

        override fun drawContent(canvas: Canvas, p: Palette) {
            paint.color = p.ink
            val m = paint.fontMetrics
            canvas.drawText(words, shape.centerX() - paint.measureText(words) / 2f, shape.centerY() - (m.ascent + m.descent) / 2f, paint)
        }
    }
}

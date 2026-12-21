package libri.app.screens.library

import android.content.Context
import android.os.Build
import android.view.View
import libri.app.kit.Label
import libri.app.kit.SheetPanel
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.shell.MainActivity
import libri.app.shell.Screen
import libri.app.shell.Sheet
import libri.core.reader.isEinkMaker
import libri.core.reader.withStillScreen

/**
 * E-ink offered once, on the first shelf shown, on a device whose maker or brand makes e-ink readers (EinkMakers) while
 * E-ink is off. Either answer, or the sheet closed any other way, is kept (AppSettings.stillScreenAsked) and it is not
 * offered again. Only "Turn E-ink on" turns it on: Libri never turns E-ink on by itself.
 */
internal class StillScreenOffer private constructor(private val answered: (on: Boolean) -> Unit) : Sheet() {
    private var on = false

    override fun create(context: Context): View = SheetPanel(context, Strings.Library.EINK_OFFER, host.bottomInset()).apply {
        body.addView(Label(context, Tokens.BODY).apply {
            text = Strings.Library.EINK_OFFER_WORDS
            setPadding(0, 0, 0, Tokens.dp(context, Tokens.S4))
        })
        keys(
            WideKey(context, Strings.Library.NOT_NOW, chevron = false).apply { onTap { host.sheets.close() } },
            WideKey(context, Strings.Library.TURN_EINK_ON, chevron = false).apply {
                strong = true
                onTap { on = true; host.sheets.close() }
            },
        )
    }

    override fun onClose() = answered(on)

    companion object {
        /** Looked at once a run, on the first shelf shown. Main thread. */
        private var looked = false

        /**
         * The shelf is shown: the first time it is on top with no sheet open, once the settings are read, the offer is
         * made if it is due. Main thread.
         */
        fun onShelf(host: MainActivity, shelf: Screen) {
            if (looked) return
            host.app.whenSettings {
                if (looked || host.isDestroyed || host.screens.all().lastOrNull() !== shelf || host.sheets.open != null) return@whenSettings
                looked = true
                val s = host.app.settings
                if (s.stillScreen || s.stillScreenAsked) return@whenSettings
                if (!isEinkMaker(Build.MANUFACTURER.orEmpty()) && !isEinkMaker(Build.BRAND.orEmpty())) return@whenSettings
                host.sheets.show(StillScreenOffer { on -> answer(host, on) })
            }
        }

        /** Kept as asked; turned on only by its key, as Settings › General turns it on (withStillScreen), with no fade. */
        private fun answer(host: MainActivity, on: Boolean) {
            val app = host.app
            val asked = app.settings.copy(stillScreenAsked = true)
            if (!on) { app.saveSettings(asked); return }
            val next = withStillScreen(asked, true)
            app.saveSettings(next)
            host.repaint(app.lookOf(next))
        }
    }
}

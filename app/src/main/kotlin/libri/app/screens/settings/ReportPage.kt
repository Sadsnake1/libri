package libri.app.screens.settings

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import libri.app.kit.Icon
import libri.app.kit.Label
import libri.app.kit.Strings
import libri.app.kit.Tokens
import libri.app.kit.WideKey
import libri.app.kit.lineHeightEm
import libri.app.platform.AudioDecode
import libri.app.platform.Device
import libri.app.platform.PdfDoc
import libri.app.shell.App
import libri.app.shell.LastExit
import libri.app.shell.Timings
import libri.core.Unnamed
import libri.core.Updates
import libri.core.reader.themeOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Report a problem: what Libri noted lately, copied as one text for a GitHub issue the reader pastes (Libri sends
 * nothing), with every file's name cut out (Unnamed) before it is copied.
 */
class ReportPage : SettingsPage(Strings.Settings.REPORT_PROBLEM) {
    override fun fill(context: Context) {
        val w = Strings.Settings
        add(Label(context, Tokens.BODY).apply { text = w.REPORT_TEXT; lineHeightEm(1.4f) }, Tokens.S3)
        add(Label(context, Tokens.KEY_TEXT, muted = true).apply { text = w.REPORT_PASTE; lineHeightEm(1.45f) }, Tokens.S3)
        add(WideKey(context, w.COPY_REPORT, icon = Icon.Copy, chevron = false).apply {
            strong = true
            onTap { copy(context) }
        }, Tokens.S6)
        add(WideKey(context, w.OPEN_GITHUB, icon = Icon.Web, chevron = false).apply {
            onTap { if (!app.platform.system.openLink(Updates.NEW_ISSUE)) toast(w.NO_BROWSER) }
        }, Tokens.S4)
    }

    /** The report made off the main thread (the last crash is a file), put on the clipboard on it. */
    private fun copy(context: Context) {
        val phone = phone(context)
        app.threads.background {
            val text = Unnamed.of(report(app, phone))
            app.threads.main {
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(Strings.Settings.REPORT_SUBJECT, text))
                toast(Strings.Settings.REPORT_COPIED)
            }
        }
    }

    /** This phone and Libri's version; read on the main thread, where the display is. */
    private fun phone(context: Context): String {
        val w = Strings.Settings
        val m = context.resources.displayMetrics
        val am = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val info = try { context.packageManager.getPackageInfo(context.packageName, 0) } catch (e: Exception) { null }
        val hz = context.display?.refreshRate ?: 60f
        val shader = if (Device.kitShaded) w.REPORT_SHADER_ON else w.reportShaderOff(Device.kitProblem)
        return w.reportPhone(info?.versionName ?: "?", Build.VERSION.RELEASE, Build.MODEL, m.widthPixels, m.heightPixels, hz,
            Runtime.getRuntime().availableProcessors(), memory.totalMem / 1073741824.0) + "\n" +
            w.reportPhoneMore(info?.longVersionCode ?: 0, Build.MANUFACTURER, Build.VERSION.SDK_INT, m.densityDpi, am?.memoryClass ?: 0, shader) + "\n" +
            w.reportPaths(PdfDoc.sExtension(), PdfDoc.way(), AudioDecode.ownWay)
    }

    private fun report(app: App, phone: String): String {
        val w = Strings.Settings
        val s = app.settings
        val now = themeOf(s)
        val t = now.theme
        val b = StringBuilder(w.reportTitle(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date()))).append("\n\n")
        b.append("```\n").append(phone).append("\n```\n\n")
        fun fold(title: String, text: String) {
            b.append("<details><summary>").append(title).append("</summary>\n\n```\n").append(text.trim()).append("\n```\n</details>\n\n")
        }
        fold(w.REPORT_SETTINGS, w.reportType(s.font, s.fontSize, s.fontWeight, s.lineHeight, s.justify, s.hyphenate, s.dropCaps) + "\n" +
            w.reportLook(now.dark, t.paper, t.paperScale, t.ink, t.inkStrength, t.textOpacity) + "\n" +
            w.reportTurns(s.turnAnimation, s.scrollText, s.statusBarWhileReading))
        fold(w.REPORT_STEPS, app.crash.recent().lines().takeLast(STEPS).joinToString("\n").ifBlank { w.REPORT_NONE })
        fold(w.REPORT_TIMES, Timings.lines().joinToString("\n").ifBlank { w.REPORT_NONE })
        fold(w.REPORT_FRAMES, Timings.frameLines().joinToString("\n").ifBlank { w.REPORT_NONE })
        app.crash.last()?.let { fold(w.REPORT_CRASH, it) }
        LastExit.line?.let { fold(w.LAST_CLOSE, it) }
        val pairs = app.sync.states()
        if (pairs.isNotEmpty()) fold(w.REPORT_PAIRS, pairs.withIndex().joinToString("\n") { (i, line) -> "${i + 1}. $line" })
        val sync = app.sync.log.all().take(SYNC_ENTRIES)
        if (sync.isNotEmpty()) {
            val l = Strings.SyncLog
            fold(w.REPORT_SYNC, sync.joinToString("\n\n") { e ->
                listOfNotNull(
                    l.syncWhen(e.at, e.version),
                    l.syncEntry(e.way, e.found, e.fit, e.wide, e.voiceMinutes),
                    l.syncSeconds(e.voiceS, e.decodingS, e.layingS, e.allS),
                    e.note.takeIf { it.isNotEmpty() }?.let { "  $it" },
                ).plus(e.lines).joinToString("\n")
            })
        }
        return b.toString()
    }

    private companion object {
        /** The last steps and the Sync log's newest entries the report holds. */
        const val STEPS = 80
        const val SYNC_ENTRIES = 10
    }
}

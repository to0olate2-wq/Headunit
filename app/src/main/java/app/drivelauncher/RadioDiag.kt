package app.drivelauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Settings > Radio diagnostics. Finds out how this unit's own radio app can be controlled.
 * It lists what is installed and sends the usual control signals one at a time, so the owner can
 * watch the radio and say which ones did something. Android never says whether a broadcast was
 * heard, so every button only reports "sent".
 */
object RadioDiag {
    private val WORDS = listOf("radio", "tuner", "fm", "syu", "unisoc", "mcu", "dofun", "carradio", "ms.toolkit", "zlink", "zhuoyi", "uis")

    private fun isRadioish(s: String): Boolean {
        val l = s.lowercase()
        return WORDS.any { it in l } && "drivelauncher" !in l
    }

    @Suppress("DEPRECATION")
    fun report(ctx: Context): String {
        val pm = ctx.packageManager
        val sb = StringBuilder()
        sb.append("Radio app picked by launcher: ").append(Radio.findRadioApp(ctx) ?: "none found").append('\n')
        sb.append("Vendor tuner service answered: ").append(Radio.available).append('\n')
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS
        val pkgs = try { pm.getInstalledPackages(flags) } catch (e: Exception) { Diag.log("radio diag: ${e.javaClass.simpleName} ${e.message}"); emptyList() }
        sb.append("Installed packages: ").append(pkgs.size).append('\n')
        val hits = pkgs.filter { p ->
            isRadioish(p.packageName) || isRadioish(p.applicationInfo?.loadLabel(pm)?.toString() ?: "")
        }.sortedBy { it.packageName }
        sb.append("Radio-related packages: ").append(hits.size).append("\n\n")
        for (p in hits.take(14)) {
            val label = p.applicationInfo?.loadLabel(pm)?.toString() ?: ""
            sb.append(p.packageName).append("  (").append(label).append(")\n")
            val launch = pm.getLaunchIntentForPackage(p.packageName)?.component?.className
            if (launch != null) sb.append("  open: ").append(launch.substringAfterLast('.')).append('\n')
            p.services?.take(6)?.forEach { sb.append("  service ").append(if (it.exported) "[exp] " else "").append(it.name.substringAfterLast('.')).append('\n') }
            p.receivers?.take(8)?.forEach { sb.append("  receiver ").append(if (it.exported) "[exp] " else "").append(it.name.substringAfterLast('.')).append('\n') }
            Diag.log("radio diag: ${p.packageName} services=${p.services?.size ?: 0} receivers=${p.receivers?.size ?: 0}")
        }
        val notes = Diag.recentNotes(25).filter { isRadioish(it.pkg) || isRadioish(it.title) }
        sb.append("\nRadio notifications seen: ").append(notes.size).append('\n')
        notes.take(4).forEach { sb.append("  ").append(it.pkg).append(" | ").append(it.title).append(" | ").append(it.text).append(" | ").append(it.flags).append('\n') }
        return sb.toString()
    }

    private fun key(ctx: Context, code: Int) {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        val t = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
    }

    private fun buttonTo(ctx: Context, pkg: String, code: Int) {
        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val i = Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(pkg)
            i.putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(a, code))
            ctx.sendBroadcast(i)
        }
    }

    private fun command(ctx: Context, cmd: String) {
        ctx.sendBroadcast(Intent("com.android.music.musicservicecommand").putExtra("command", cmd))
    }

    fun show(a: MainActivity) {
        val pad = S.i(14)
        val out = TextView(a).apply {
            typeface = Typeface.MONOSPACE; textSize = 12f; setTextColor(C.TEXT); setPadding(pad, pad, pad, pad)
            text = "Reading packages..."
        }
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val log = StringBuilder()
        fun say(s: String) { Diag.log("radio diag: $s"); log.append(s).append('\n') }
        val pkg = Radio.findRadioApp(a)
        fun btn(label: String, run: () -> Unit) {
            col.addView(Button(a).apply {
                text = label; isAllCaps = false
                setOnClickListener {
                    try { run(); say("sent: $label"); toast(a, "Sent: $label") } catch (e: Exception) { say("failed: $label ${e.javaClass.simpleName} ${e.message}"); toast(a, "Failed: ${e.message}") }
                    out.text = report(a) + "\nActions:\n" + log
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, S.i(48)))
        }
        btn("Open the radio app") { if (pkg == null || !Apps.launch(a, pkg)) throw IllegalStateException("no radio app found") }
        btn("Media key: next") { key(a, KeyEvent.KEYCODE_MEDIA_NEXT) }
        btn("Media key: previous") { key(a, KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
        btn("Media key: play/pause") { key(a, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
        btn("Radio app only: next") { buttonTo(a, pkg ?: throw IllegalStateException("no radio app found"), KeyEvent.KEYCODE_MEDIA_NEXT) }
        btn("Radio app only: previous") { buttonTo(a, pkg ?: throw IllegalStateException("no radio app found"), KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
        btn("Radio app only: play/pause") { buttonTo(a, pkg ?: throw IllegalStateException("no radio app found"), KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) }
        btn("Music broadcast: next") { command(a, "next") }
        btn("Music broadcast: previous") { command(a, "previous") }
        btn("Music broadcast: toggle pause") { command(a, "togglepause") }
        btn("Tuner service: seek up (SYU)") { Radio.seekUp() }
        btn("Tuner service: seek down (SYU)") { Radio.seekDown() }
        val wrap = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(out)
        wrap.addView(col)
        val sv = ScrollView(a).apply { addView(wrap) }
        a.dialog().setTitle("Radio diagnostics").setView(sv).setPositiveButton("Close", null).show()
        out.text = report(a)
    }

    private fun toast(ctx: Context, s: String) = android.widget.Toast.makeText(ctx, s, android.widget.Toast.LENGTH_SHORT).show()
}

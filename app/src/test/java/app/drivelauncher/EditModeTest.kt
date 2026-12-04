package app.drivelauncher

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream

/** Long-presses real cards on the Tesla home pages and runs every item of the edit menu. Prints a report. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditModeTest {
    private val report = StringBuilder()
    private fun say(s: String) { report.appendLine(s); println("EDITTEST: $s") }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun shot(act: MainActivity, name: String, dialog: Boolean) {
        idle()
        val v = if (dialog) (ShadowDialog.getLatestDialog()?.window?.decorView ?: act.window.decorView) else act.window.decorView
        if (v.width <= 0 || v.height <= 0) { say("no size for $name"); return }
        val bmp = Bitmap.createBitmap(act.window.decorView.width, act.window.decorView.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        act.window.decorView.draw(c)
        if (dialog) { c.drawColor(0x99000000.toInt()); c.save(); c.translate(((bmp.width - v.width) / 2).toFloat(), ((bmp.height - v.height) / 2).toFloat()); v.draw(c); c.restore() }
        val dir = File("build/screens").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The deepest long-clickable view under screen point (x, y). */
    private fun hit(v: View, x: Int, y: Int): View? {
        val r = Rect(); val loc = IntArray(2)
        v.getLocationOnScreen(loc); r.set(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        if (!v.isShown || !r.contains(x, y)) return null
        if (v is ViewGroup) for (i in v.childCount - 1 downTo 0) hit(v.getChildAt(i), x, y)?.let { return it }
        return if (v.isLongClickable) v else null
    }

    private fun dlg(): AlertDialog? = ShadowDialog.getLatestDialog() as? AlertDialog

    private fun tagged(): List<View> {
        val d = dlg()?.takeIf { it.isShowing } ?: return emptyList()
        val out = ArrayList<View>()
        fun walk(v: View) {
            val t = v.tag
            if (t is String && (t.startsWith("pick:") || t.startsWith("act:"))) out.add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(d.window!!.decorView)
        return out
    }

    private fun items(): List<String> {
        val t = tagged()
        if (t.isNotEmpty()) return t.map { it.tag as String }
        val lv: ListView = dlg()?.takeIf { it.isShowing }?.listView ?: return emptyList()
        return (0 until lv.adapter.count).map { lv.adapter.getItem(it).toString() }
    }

    private fun click(i: Int) {
        val t = tagged()
        if (t.isNotEmpty()) { t[i].performClick(); idle(); return }
        val d = dlg() ?: return; d.listView.performItemClick(null, i, d.listView.adapter.getItemId(i)); idle()
    }

    private fun pagesNow() = HomePages.load().joinToString(" | ") { it.layout + ":" + it.cards.joinToString(",") }

    @Test @Config(sdk = [34], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun editMenu() {
        val app = RuntimeEnvironment.getApplication()
        Prefs.init(app); Prefs.obdMode = "off"; Prefs.saverMin = 0; Prefs.autoUpdate = false; Prefs.sb("setupDone", true)
        Prefs.theme = "night"; Prefs.skin = Skin.TESLA; Prefs.pages = ""
        val ctrl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = ctrl.get()
        Obd.stop(); Gps.permission = true; Gps.speedKmh = 42f; Gps.lastFix = SystemClock.elapsedRealtime()
        Gps.lat = 13.7466; Gps.lon = 100.5393; Gps.bearing = 45f
        act.rebuild(); idle()
        say("start pages: " + pagesNow())
        // 1. real long presses on each card of both pages
        val spots = listOf(
            Triple(0, "page1 car/hero", 200 to 330), Triple(0, "page1 map", 850 to 300), Triple(0, "page1 strip", 640 to 595),
            Triple(1, "page2 hero", 400 to 330), Triple(1, "page2 radio", 1030 to 100), Triple(1, "page2 music", 1030 to 420))
        for ((pg, label, p) in spots) {
            act.showHome(pg); idle()
            val v = hit(act.window.decorView, p.first, p.second)
            if (v == null) { say("LONGPRESS $label: NO long-clickable view at $p"); continue }
            val ok = v.performLongClick(); idle()
            val d = dlg()
            say("LONGPRESS $label: view=${v.javaClass.simpleName} handled=$ok dialog=${d?.isShowing} items=${items().size}")
            if (label == "page1 map" || label == "page2 radio") shot(act, "edit-menu-" + label.replace(' ', '-').replace('/', '-'), true)
            d?.dismiss(); idle()
        }
        // 2. every menu item on page 2, card 2 (the Radio card)
        act.showHome(1); idle()
        act.editCard(1, 1); idle()
        val menu = items()
        say("MENU (${menu.size}): " + menu.joinToString(" / ") { it.trim() })
        dlg()?.dismiss()
        for (i in menu.indices) {
            val label = menu[i].trim()
            try {
                Prefs.pages = ""; HomePages.load(); act.rebuild(); idle(); act.showHome(1); idle()
                act.editCard(1, 1); idle()
                click(i)
                // follow-up dialog (layout list, confirm, widget list): take its first item or press OK
                var extra = dlg()
                var note = ""
                if (extra != null && extra.isShowing) {
                    val its = items()
                    if (its.isNotEmpty() && its.size > 1) { note = "follow-up list ${its.size} items"; click(0) }
                    else { note = "confirm dialog"; extra.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick(); idle() }
                }
                say("ITEM '$label' -> $note pages=" + pagesNow())
            } catch (e: Throwable) {
                say("ITEM '$label' CRASH ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        // 3. layouts for page 2
        for ((id, name) in HomePages.LAYOUTS) {
            try {
                Prefs.pages = ""; act.rebuild(); idle(); act.showHome(1); idle()
                act.editCard(1, 0); idle()
                val m = items(); val idx = m.indexOfFirst { it == "act:layout" }
                click(idx); idle()
                val ls = HomePages.LAYOUTS.keys.toList().indexOf(id)
                click(ls); idle()
                act.showHome(1); Thread.sleep(300); idle()
                say("LAYOUT $id ok pages=" + pagesNow())
                shot(act, "edit-layout-$id", false)
            } catch (e: Throwable) { say("LAYOUT $id CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        // 4. every card type into page 2 slot 1
        for ((type, name) in HomePages.CARD_TYPES) {
            try {
                Prefs.pages = ""; act.rebuild(); idle(); act.showHome(1); idle()
                act.editCard(1, 1); idle()
                val m = items(); val idx = m.indexOfFirst { it == "pick:$type" }
                click(idx); idle(); act.showHome(1); Thread.sleep(200); idle()
                val cur = HomePages.load()[1].cards[1]
                say("CARD $type -> slot is '$cur' ${if (cur == type) "ok" else "MISMATCH"}")
                shot(act, "edit-card-$type", false)
            } catch (e: Throwable) { say("CARD $type CRASH ${e.javaClass.simpleName}: ${e.message}") }
        }
        File("build/screens").mkdirs()
        File("build/screens/edit-report.txt").writeText(report.toString())
        ctrl.pause().stop().destroy()
    }
}

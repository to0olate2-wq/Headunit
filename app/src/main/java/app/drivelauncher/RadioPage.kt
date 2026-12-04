package app.drivelauncher

import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Radio screen: the unit's own FM/AM tuner with a big frequency, band switch,
 * seek/step buttons and six presets per band. When the unit has no direct
 * tuner link the screen offers to open the unit's own radio app instead.
 */
class RadioPage(private val a: MainActivity, portrait: Boolean) {
    val view = a.vbox(16f)

    private val freq: TextView = a.label(80f, C.TEXT, F.display).tnum()
    private val unit: TextView = a.label(20f, C.MUTED, F.semibold)
    private val ps: TextView = a.label(20f, C.TEXT3, F.semibold)
    private val rt: TextView = a.label(13f, C.MUTED, F.regular, lines = 2).apply { setLineSpacing(0f, 1.2f); gravity = Gravity.CENTER }
    private val state: TextView = a.pill()
    private val fmBtn: TextView
    private val amBtn: TextView
    private val powerBtn: TextView
    private val presetTiles = Array(6) { presetTile(it) }
    private val fallback: LinearLayout
    private val openAppBtn: TextView

    private fun big(text: String): TextView = a.label(17f, C.TEXT2, F.semibold).apply {
        this.text = text
        gravity = Gravity.CENTER
        background = Skin.panel(C.CARD2, 16f)
        pad(12f, 0f)
        isClickable = true
        isFocusable = true
    }

    private fun presetTile(i: Int): TextView = a.label(20f, C.TEXT, F.numeric).apply {
        gravity = Gravity.CENTER
        background = Skin.panel(C.CARD2, 16f)
        pad(8f, 0f)
        isClickable = true
        isFocusable = true
        contentDescription = "Preset ${i + 1}"
        setOnClickListener {
            Radio.presets(Radio.band)[i]?.let { p ->
                Radio.recallPreset(p)?.let { msg -> android.widget.Toast.makeText(a, msg, android.widget.Toast.LENGTH_SHORT).show() }
                a.nudge()
            }
        }
        setOnLongClickListener {
            if (Radio.freqKhz > 0) {
                Radio.savePreset(Radio.band, i, Radio.Preset(Radio.freqKhz, Radio.rdsPs))
                a.nudge()
            }
            true
        }
    }

    init {
        view.pad(if (portrait) 20f else 32f, if (portrait) 20f else 10f, if (portrait) 20f else 32f, if (portrait) 20f else 10f)

        // header
        val head = a.hbox(14f)
        head.addView(a.label(30f, C.TEXT, F.bold).apply { text = "Radio" }, lp(0, WRAP, 1f))
        head.addView(state, lp(WRAP, WRAP))
        view.addView(head, lp(MATCH, WRAP))

        // frequency block
        val center = a.vbox(6f)
        center.gravity = Gravity.CENTER_HORIZONTAL
        val frow = a.hbox(10f).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL }
        frow.addView(freq, lp(WRAP, WRAP))
        frow.addView(unit, lp(WRAP, WRAP).apply { bottomMargin = S.i(12) })
        center.addView(frow, lp(WRAP, WRAP))
        center.addView(ps, lp(WRAP, WRAP))
        center.addView(rt, lp(MATCH, WRAP).apply { topMargin = S.i(4) })
        view.addView(center, lp(MATCH, 0, 1f))

        // band + power
        val bar = a.hbox(10f)
        fmBtn = big("FM"); amBtn = big("AM")
        fmBtn.setOnClickListener { Radio.setBand(Radio.Band.FM); a.nudge() }
        amBtn.setOnClickListener { Radio.setBand(Radio.Band.AM); a.nudge() }
        val bands = a.hbox(8f)
        bands.addView(fmBtn, lp(S.i(120), S.i(56)))
        bands.addView(amBtn, lp(S.i(120), S.i(56)))
        bar.addView(bands, lp(WRAP, WRAP))
        bar.addView(a.spacer(), lp(0, 1, 1f))
        powerBtn = big("On")
        powerBtn.setOnClickListener {
            if (Radio.powered) Radio.powerOff() else Radio.powerOn()
            a.nudge()
        }
        bar.addView(powerBtn, lp(S.i(140), S.i(56)))
        view.addView(bar, lp(MATCH, WRAP))

        // tuning controls
        val ctl = a.hbox(10f)
        val seekDown = big("Seek −").apply { setOnClickListener { Radio.seekDown(); a.nudge() } }
        val stepDown = big("−").apply {
            setOnClickListener { Radio.stepDown(); a.nudge() }
            contentDescription = "One step down"
        }
        val stepUp = big("+").apply {
            setOnClickListener { Radio.stepUp(); a.nudge() }
            contentDescription = "One step up"
        }
        val seekUp = big("Seek +").apply { setOnClickListener { Radio.seekUp(); a.nudge() } }
        ctl.addView(seekDown, lp(0, S.i(64), 1.2f))
        ctl.addView(stepDown, lp(0, S.i(64), 1f))
        ctl.addView(stepUp, lp(0, S.i(64), 1f))
        ctl.addView(seekUp, lp(0, S.i(64), 1.2f))
        view.addView(ctl, lp(MATCH, WRAP))

        // presets
        val grid = a.vbox(10f)
        for (r in 0..1) {
            val row = a.hbox(10f)
            for (cix in 0..2) row.addView(presetTiles[r * 3 + cix], lp(0, S.i(64), 1f))
            grid.addView(row, lp(MATCH, WRAP))
        }
        view.addView(grid, lp(MATCH, WRAP).apply { topMargin = S.i(4) })
        view.addView(a.label(13f, C.MUTED, F.regular).apply {
            text = "Tap a preset to tune. Touch and hold a preset to save the current station."
        }, lp(MATCH, WRAP).apply { topMargin = S.i(2) })

        // fallback panel (no direct tuner link on this unit)
        fallback = a.vbox(8f)
        fallback.background = cardBg()
        fallback.pad(20f)
        fallback.addView(a.label(17f, C.TEXT, F.semibold).apply { text = "No direct tuner link on this unit" }, lp(MATCH, WRAP))
        fallback.addView(a.label(14f, C.TEXT2, F.regular, lines = 3).apply {
            text = "This unit does not expose its radio to apps. Open the unit's own radio app; the seek buttons still work through the standard media keys."
        }, lp(MATCH, WRAP))
        openAppBtn = big("Open the radio app")
        openAppBtn.setOnClickListener {
            val pkg = Radio.findRadioApp(a)
            if (pkg != null) Apps.launch(a, pkg)
        }
        fallback.addView(openAppBtn, lp(WRAP, S.i(56)))
        view.addView(fallback, lp(MATCH, WRAP))
    }

    private fun seg(b: TextView, on: Boolean) {
        b.background = Skin.panel(if (on) C.accent else C.CARD2, 16f)
        b.setTextColor(if (on) C.ON_ACCENT else C.TEXT2)
    }

    fun update() {
        val on = Radio.available
        for (v in listOf(freq, unit, ps, rt)) v.alpha = if (on) 1f else 0.35f
        freq.put(if (Radio.freqKhz > 0) Radio.freqText(Radio.band, Radio.freqKhz) else "--")
        unit.put(Radio.unitText(Radio.band))
        ps.put(when {
            Radio.searching -> "Searching…"
            Radio.rdsPs.isNotEmpty() -> Radio.rdsPs
            on && Radio.powered -> "No station info"
            else -> ""
        })
        rt.put(Radio.rdsRt)
        ps.showIf(ps.text.isNotEmpty()); rt.showIf(rt.text.isNotEmpty())
        state.pillState(when {
            !on -> "Radio app only"
            !Radio.powered -> "Off"
            Radio.stereo -> "Stereo"
            else -> "Mono"
        }, if (on && Radio.powered) 0 else 2)
        seg(fmBtn, Radio.band == Radio.Band.FM); seg(amBtn, Radio.band == Radio.Band.AM)
        powerBtn.put(if (Radio.powered) "Off" else "On")
        powerBtn.background = Skin.panel(if (Radio.powered) C.accent else C.CARD2, 16f)
        powerBtn.setTextColor(if (Radio.powered) C.ON_ACCENT else C.TEXT2)
        val presets = Radio.presets(Radio.band)
        presetTiles.forEachIndexed { i, t ->
            val p = presets[i]
            val playing = p != null && p.freqKhz == Radio.freqKhz
            t.put(if (p == null) "—" else Radio.freqText(Radio.band, p.freqKhz) + if (p.name.isNotEmpty()) "\n" + p.name else "")
            t.background = Skin.panel(if (playing) C.accent else C.CARD2, 16f)
            t.setTextColor(if (playing) C.ON_ACCENT else if (p == null) C.MUTED else C.TEXT)
        }
        fallback.showIf(!on)
    }
}

/** Compact home-screen card: current station, seek buttons, tap for the full Radio screen. */
class RadioCard(private val a: MainActivity) : Card {
    override val view: LinearLayout = a.hbox(14f)
    private val freq: TextView = a.label(34f, C.TEXT, F.numeric).tnum()
    private val name: TextView = a.label(14f, C.MUTED, F.medium, lines = 2).apply { setLineSpacing(0f, 1.15f) }
    private val power = IconBtn(a, Ic.RADIO, 22f)
    private val prev = IconBtn(a, Ic.PREV, 22f)
    private val next = IconBtn(a, Ic.NEXT, 22f)

    init {
        view.background = cardBg()
        view.pad(16f)
        view.gravity = Gravity.CENTER_VERTICAL
        val mid = a.vbox(2f)
        mid.addView(a.caption("Radio"), lp(WRAP, WRAP))
        mid.addView(freq, lp(WRAP, WRAP))
        mid.addView(name, lp(MATCH, WRAP))
        view.addView(mid, lp(0, WRAP, 1f))
        for (b in listOf(power, prev, next)) {
            b.bgColor = C.CARD2
            view.addView(b, lp(S.i(52), S.i(52)))
        }
        power.setOnClickListener { if (Radio.powered) Radio.powerOff() else Radio.powerOn(); a.nudge() }
        prev.setOnClickListener { Radio.seekDown(); a.nudge() }
        next.setOnClickListener { Radio.seekUp(); a.nudge() }
        view.setOnClickListener { a.show(MainActivity.Page.RADIO) }
    }

    override fun update() {
        Radio.bind(a)
        freq.put(if (Radio.freqKhz > 0) Radio.freqText(Radio.band, Radio.freqKhz) else "--")
        name.put(when {
            !Radio.available -> "Tap to open Radio"
            !Radio.powered -> "Off"
            Radio.rdsPs.isNotEmpty() -> "${Radio.rdsPs} · ${Radio.unitText(Radio.band)}"
            else -> Radio.unitText(Radio.band)
        })
        power.set(fg = if (Radio.powered) C.accent else C.MUTED)
        prev.showIf(Radio.available && Radio.powered); next.showIf(Radio.available && Radio.powered)
    }
}

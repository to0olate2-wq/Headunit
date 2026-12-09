package app.drivelauncher

import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Settings: one flat list, no nested groups, plus the diagnostics box at the bottom. */
class SourcesPage(private val a: MainActivity, portrait: Boolean, private val w: Int, private val h: Int) {
    val view = ScrollView(a)

    private val diag: TextView = a.label(12f, C.TEXT2, F.regular, lines = 400).apply {
        typeface = Typeface.MONOSPACE
        isSingleLine = false
        ellipsize = null
        setLineSpacing(0f, 1.2f)
        setTextIsSelectable(true)
    }
    private var diagAt = -100_000L
    private val segs = ArrayList<Pair<List<TextView>, () -> Int>>()
    private val dyn = ArrayList<() -> Unit>()
    private var segKey = ""

    private fun button(text: String): TextView = a.label(14f, C.TEXT3, F.semibold).apply {
        this.text = text
        gravity = Gravity.CENTER
        background = roundBg(C.CARD2, 12f, C.BORDER2)
        pad(16f, 0f)
        isClickable = true
        isFocusable = true
    }

    init {
        val col = a.vbox(12f)
        col.pad(0f, 0f, 0f, 12f)

        // header
        val head = if (portrait) a.vbox(12f) else a.hbox(24f)
        val titles = a.vbox(6f)
        titles.addView(a.label(32f, C.TEXT, F.bold).apply { text = "Settings" }, lp(MATCH, WRAP))
        head.addView(titles, if (portrait) lp(MATCH, WRAP) else lp(0, WRAP, 1f))
        val info = a.hbox(24f)
        info.background = roundBg(C.CARD, 16f, C.BORDER)
        info.pad(20f, 14f)
        fun kv(k: String, v: String) {
            val b = a.vbox(2f)
            b.addView(a.caption(k, 11f), lp(WRAP, WRAP))
            b.addView(a.label(16f, C.TEXT, F.semibold).apply { text = v }, lp(WRAP, WRAP))
            info.addView(b, lp(WRAP, WRAP))
        }
        kv("Unit", Build.MODEL.take(18))
        kv("Android", Build.VERSION.RELEASE)
        kv("Screen", "${w}×${h}")
        kv("Version", BuildConfig.VERSION_NAME)
        head.addView(info, lp(WRAP, WRAP))
        col.addView(head, lp(MATCH, WRAP).apply { leftMargin = S.i(8); rightMargin = S.i(8); bottomMargin = S.i(4) })

        // one flat settings card
        val g = a.vbox(4f)
        g.background = cardBg()
        g.pad(20f, 12f)
        col.addView(g, lp(MATCH, WRAP))

        fun row(name: String, vararg controls: View) {
            val r = a.hbox(10f)
            r.addView(a.label(16f, C.TEXT2, F.medium, lines = 2).apply { text = name }, lp(0, WRAP, 1f))
            controls.forEach { r.addView(it, lp(WRAP, if (it is LinearLayout) WRAP else S.i(44))) }
            g.addView(r, lp(MATCH, WRAP).apply { topMargin = S.i(4); bottomMargin = S.i(4) })
        }
        fun dynButton(text: () -> String, click: () -> Unit): TextView = button(text()).also { b ->
            b.setOnClickListener { click() }
            dyn.add { b.put(text()) }
        }

        // theme
        val themes = a.hbox(12f, center = false)
        for ((id, name) in Skin.NAMES) {
            val tile = a.vbox(6f)
            val pv = ThemePreview(a, id).apply { chosen = id == Prefs.skin }
            tile.addView(pv, lp(S.i(168), S.i(96)))
            tile.addView(a.label(14f, if (id == Prefs.skin) C.TEXT else C.TEXT2, F.semibold).apply { text = name; gravity = Gravity.CENTER }, lp(MATCH, WRAP))
            tile.isClickable = true
            tile.contentDescription = "Theme $name"
            tile.setOnClickListener { if (Prefs.skin != id) { Prefs.skin = id; a.rebuild(); a.show(MainActivity.Page.SOURCES) } }
            themes.addView(tile, lp(S.i(168), WRAP))
        }
        val themeScroll = android.widget.HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(themes) }
        g.addView(a.label(16f, C.TEXT2, F.medium).apply { text = "Theme" }, lp(MATCH, WRAP).apply { topMargin = S.i(8) })
        g.addView(themeScroll, lp(MATCH, WRAP).apply { topMargin = S.i(6); bottomMargin = S.i(8) })

        val swatches = a.hbox(10f)
        for (c in C.ACCENTS) {
            val swatch = IconBtn(a, if (c == C.accent) Ic.CHECK else Ic.DASH, 20f)
            swatch.bgColor = c
            swatch.circle = true
            swatch.fg = if (c == C.accent) C.ON_ACCENT else c
            swatch.sw = 2.4f
            swatch.contentDescription = "Accent colour"
            swatch.setOnClickListener { Prefs.accent = c; C.accent = c; a.rebuild() }
            swatches.addView(swatch, lp(S.i(44), S.i(44)))
        }
        row("Accent colour", swatches)

        // home-screen car: paint colours or the owner's own photo
        val paints = a.hbox(8f)
        for ((key, v) in CarArt.COLORS) {
            val sw = IconBtn(a, if (key == Prefs.carColor && !Prefs.carPhoto && Prefs.carPreset.isEmpty()) Ic.CHECK else Ic.DASH, 18f)
            sw.bgColor = v.second; sw.circle = true; sw.sw = 2.4f
            sw.fg = if (key == Prefs.carColor && !Prefs.carPhoto && Prefs.carPreset.isEmpty()) (if (key == "white" || key == "silver") C.ON_ACCENT else 0xFFFFFFFF.toInt()) else v.second
            sw.contentDescription = "Car colour ${v.first}"
            sw.setOnClickListener { Prefs.carColor = key; Prefs.carPhoto = false; Prefs.carPreset = ""; CarArt.reset(); a.rebuild(); a.show(MainActivity.Page.SOURCES) }
            paints.addView(sw, lp(S.i(40), S.i(40)))
        }
        row("Car colour (home screen car)", paints)
        row("Home car (rendered model)",
            segmented(listOf("Sportback", "2015 Sonata"), { if (Prefs.carBody == "s3") 1 else 0 }) { i ->
                Prefs.carBody = if (i == 1) "s3" else ""
                Prefs.carPhoto = false; Prefs.carPreset = ""
                CarArt.reset(); a.rebuild(); a.show(MainActivity.Page.SOURCES)
            })
        row("Number plate text on the Sonata (blank = no text)",
            dynButton({ Plate.clean(Prefs.plateText).ifEmpty { "Blank plate" } }) {
                a.form("Number plate", listOf(Field("Letters and digits, up to 8", Plate.clean(Prefs.plateText), false)), null) { v, _ ->
                    Prefs.plateText = Plate.clean(v[0]); CarArt.reset(); a.rebuild(); a.show(MainActivity.Page.SOURCES)
                }
            })
        row("Your own car photo instead (a cut-out picture looks best)",
            button("Choose photo").apply { setOnClickListener { a.pickImage(MainActivity.REQ_CAR) } },
            dynButton({ if (Prefs.carPhoto) "Use 3D car" else "-" }) {
                if (Prefs.carPhoto) { Prefs.carPhoto = false; Prefs.carPreset = ""; CarArt.reset(); a.rebuild(); a.show(MainActivity.Page.SOURCES) }
            })
        row("Real car photo (2015 Hyundai Sonata)",
            segmented(listOf("Off", "White", "Blue", "Silver"), { listOf("", "white", "blue", "silver").indexOf(Prefs.carPreset).coerceAtLeast(0) }) { i ->
                Prefs.carPreset = listOf("", "white", "blue", "silver")[i]
                if (Prefs.carPreset.isNotEmpty()) Prefs.carPhoto = false
                CarArt.reset(); a.rebuild(); a.show(MainActivity.Page.SOURCES)
            })
        g.addView(a.label(12.5f, C.TEXT2, F.regular).apply { text = "Sonata photos: EurovisionNim (white, blue - CC BY-SA 4.0) and Avante2025 (silver - CC BY 4.0), via Wikimedia Commons." }, lp(MATCH, WRAP).apply { topMargin = S.i(2); bottomMargin = S.i(6) })
        g.addView(a.label(12.5f, C.TEXT2, F.regular).apply { text = "2015 Sonata 3D model: 5spokehubcap (CC BY 4.0), via Sketchfab." }, lp(MATCH, WRAP).apply { topMargin = S.i(2); bottomMargin = S.i(6) })

        row("Day / night look (Auto follows sunrise and sunset)",
            segmented(listOf("Auto", "Day", "Night"), { listOf("auto", "day", "night").indexOf(Prefs.theme) }) { i ->
                Prefs.theme = listOf("auto", "day", "night")[i]; a.applyTheme()
            })
        row("Speed camera alerts (fixed cameras, works offline)", segmented(listOf("Off", "On"), { if (Prefs.speedCams) 1 else 0 }) { i -> Prefs.speedCams = i == 1 })
        row("Navigation (Map card, Maps button, your places)", segmented(listOf("Built-in map", "Google Maps", "HERE WeGo"),
            { when (Prefs.navApp) { "builtin" -> 0; "here" -> 2; else -> 1 } }) { i -> Prefs.navApp = when (i) { 0 -> "builtin"; 2 -> "here"; else -> "maps" } })
        row("Open the maps app (HERE / Google) beside the dashboard, so speed and music stay on screen",
            segmented(listOf("Full screen", "Split screen"), { if (Prefs.mapsSplit) 1 else 0 }) { i -> Prefs.mapsSplit = i == 1 })
        row("Camera data: \u00a9 OpenStreetMap contributors (ODbL), UAE fixed cameras via speedcams.world. Volunteer data: new and mobile cameras can be missing, removed ones can be listed.")
        row("Units", segmented(listOf("Metric", "Imperial"), { if (Prefs.imperial) 1 else 0 }) { i -> Prefs.imperial = i == 1; a.rebuild() })
        row("Full screen (hide system bars)", segmented(listOf("Off", "On"), { if (Prefs.fullscreen) 1 else 0 }) { i -> Prefs.fullscreen = i == 1; a.applyFullscreen() })
        row("Map angle while navigating (Tilted looks like Google Maps; Flat is lighter if the screen is slow)", segmented(listOf("Flat", "Tilted"), { if (Prefs.mapTilt) 1 else 0 }) { i -> Prefs.mapTilt = i == 1 })
        row("Your position while navigating", segmented(listOf("Blue arrow", "My car"), { if (Prefs.navCar) 1 else 0 }) { i -> Prefs.navCar = i == 1 })
        row("Home screen panels (car vs map size on the Tesla page)",
            segmented(listOf("Big map", "Balanced", "Big car"), { listOf("map", "balanced", "car").indexOf(Prefs.homeSplit).coerceAtLeast(0) }) { i ->
                Prefs.homeSplit = listOf("map", "balanced", "car")[i]; a.rebuild()
            })

        // apps and data
        row("Radio app (Automatic = find the unit's own tuner)",
            dynButton({ if (Prefs.radioApp.isEmpty()) "Automatic" else Apps.label(a, Prefs.radioApp) }) {
                a.chooseApp("Radio app", listOf("Automatic" to "")) { Prefs.radioApp = it }
            })
        row("Radio diagnostics (finds how to control the unit's radio, then photograph it)", button("Open").apply { setOnClickListener { RadioDiag.show(a) } })
        row("Offline maps for the built-in navigation (works without internet)",
            dynButton({ OfflineMaps.files(a).size.let { if (it == 0) "Add a map" else "$it map" + (if (it > 1) "s" else "") } }) { NavPage.manageMaps(a) })
        row("Saved places (Home, Work and your own)", button("Edit places").apply { setOnClickListener { Places.manage(a) } })
        row("When the car turns on, open", dynButton({
            when (val v = Prefs.autoApp) { "off", "" -> "Nothing"; else -> Apps.label(a, v) }
        }) {
            a.chooseApp("When the car turns on, open", listOf("Nothing" to "off")) { Prefs.autoApp = it }
        })
        row("Floating speedometer over other apps (CarPlay, Maps)",
            segmented(listOf("Off", "On"), { if (Prefs.bubble) 1 else 0 }) { i -> Prefs.bubble = i == 1; if (i == 1 && !Overlay.allowed(a)) a.openOverlaySettings() },
            dynButton({ if (Overlay.allowed(a)) "Allowed" else "Allow" }) { a.openOverlaySettings() })
        row("Home screen and dock layout",
            button("Reset").apply { setOnClickListener {
                a.confirm("Reset the home screen?", "Back to this theme's standard pages and dock.") {
                    Prefs.pages = ""; for (i in 0..3) Prefs.ss("dock$i", ""); a.rebuild()
                }
            } })

        // system
        row("Back up settings, places, trips and logs",
            button("Back up now").apply { setOnClickListener { a.backupNow() } },
            button("Restore…").apply { setOnClickListener { a.pickRestore() } })
        row("Drive Launcher ${BuildConfig.VERSION_NAME}",
            dynButton({ Updater.buttonText() }) { if (Updater.available) Updater.install(a) else Updater.check() })
        row("OBD2 adapter", button("Choose adapter").apply { setOnClickListener { a.chooseObd() } })
        row("Music & navigation info", button("Notification access").apply { setOnClickListener { a.openNotificationAccess() } })
        row("Setup guide: every permission in one place, with a tick when it's done",
            button("Open setup guide").apply { setOnClickListener { a.showSetup() } })
        row("Use as home screen", button("Default launcher").apply { setOnClickListener { a.openHomeSettings() } })
        row("Back to the unit's own home screen, or uninstall", button("Leave Drive Launcher").apply { setOnClickListener { a.leaveLauncher() } })

        // diagnostics
        val d = a.vbox(10f)
        d.background = cardBg()
        d.pad(20f)
        val dh = a.hbox(12f)
        dh.addView(a.caption("Diagnostics"), lp(0, WRAP, 1f))
        dh.addView(button("Save log to Downloads").apply {
            setOnClickListener {
                val msg = try { "Saved: " + Diag.save(a, diagText()) } catch (e: Exception) { "Couldn't save: ${e.message}" }
                Toast.makeText(a, msg, Toast.LENGTH_LONG).show()
            }
        }, lp(WRAP, S.i(44)))
        d.addView(dh, lp(MATCH, WRAP))
        d.addView(a.label(14f, C.MUTED, F.regular, lines = 3).apply {
            text = "If music, navigation or OBD don't show up, play a song on the phone (CarPlay) or Bluetooth, then take a photo of this box — it shows exactly what the unit shares with the launcher."
        }, lp(MATCH, WRAP))
        diag.background = roundBg(C.BG, 12f, C.BORDER)
        diag.pad(14f)
        d.addView(diag, lp(MATCH, WRAP))
        col.addView(d, lp(MATCH, WRAP))

        view.isFillViewport = true
        view.isVerticalScrollBarEnabled = true
        view.addView(col, android.widget.FrameLayout.LayoutParams(MATCH, WRAP))
        refreshSegments()
        // keep the place in the list when a setting rebuilds the screens (theme, units, colours…)
        view.viewTreeObserver.addOnScrollChangedListener { savedY = view.scrollY }
        view.post { view.scrollTo(0, savedY) }
    }

    companion object {
        private var savedY = 0
        /** Leaving Settings: next time it opens at the top. */
        fun forget() { savedY = 0 }
    }

    /** Row of option buttons; the chosen one is highlighted. */
    private fun segmented(names: List<String>, current: () -> Int, onPick: (Int) -> Unit): View {
        val box = a.hbox(6f)
        val list = ArrayList<TextView>()
        names.forEachIndexed { i, n ->
            val b = button(n)
            b.setOnClickListener { onPick(i); refreshSegments() }
            list.add(b)
            box.addView(b, lp(WRAP, S.i(44)))
        }
        segs.add(list to current)
        return box
    }

    private fun refreshSegments() {
        val key = segs.joinToString(",") { it.second().toString() }
        if (key == segKey) return
        segKey = key
        for ((list, cur) in segs) {
            val sel = cur()
            list.forEachIndexed { i, b ->
                b.background = roundBg(if (i == sel) C.accent else C.CARD2, 12f, if (i == sel) 0 else C.BORDER2)
                b.setTextColor(if (i == sel) C.ON_ACCENT else C.TEXT3)
            }
        }
    }

    private fun diagText(): String = MediaHub.describe(a) + "\n" + Obd.describe() + "\nGPS: " +
        (if (!Gps.permission) "no permission" else if (Gps.fresh) fmt("fix ±%.0f m, %d/%d satellites", Gps.accuracy, Gps.satsUsed, Gps.satsSeen) else "no fix yet (${Gps.satsSeen} satellites in view)") +
        "\nRadio: " + (if (Radio.available) "tuner linked, ${Radio.freqText(Radio.band, Radio.freqKhz)} ${Radio.unitText(Radio.band)}" else "no direct tuner link (app: " + (Radio.findRadioApp(a) ?: "none found") + ")") +
        "\nRoad limit: " + (RoadLimit.signNumber()?.let { "$it${if (RoadLimit.postedMph) " mph" else ""} ${RoadLimit.road}" } ?: "unknown") + " (" + RoadLimit.status + ")" +
        "\nNavigation: " + (if (NavHub.active) "${NavHub.pkg}: ${NavHub.title} | ${NavHub.text} | ${NavHub.sub}" else "no active route") +
        "\nDisplay over other apps: " + (if (Overlay.allowed(a)) "allowed" else "not allowed") +
        ", modify system settings: " + (if (ThemeMgr.canWriteSettings(a)) "allowed" else "not allowed") +
        "\nAuto-start: " + Prefs.autoApp + " → " + (AutoStart.target(a) ?: "nothing") + ", resume music " + Prefs.autoPlay +
        "\nTrips saved: ${Trips.list().size}, odometer ${fmt("%.1f", Odometer.km)} km, parking ${if (Parking.has) "saved" else "none"}" +
        "\nTheme: ${Skin.NAMES[Skin.id]}, ${Prefs.theme} (now ${if (C.night) "night" else "day"}), background ${Prefs.background}"

    fun update() {
        refreshSegments()
        dyn.forEach { it() }
        val now = SystemClock.elapsedRealtime()
        if (now - diagAt > 1500) {
            diagAt = now
            val sb = StringBuilder(diagText())
            val crashes = Crash.text.lines().filter { it.startsWith("=== Crash") }
            sb.append("\nCrashes: ").append(if (crashes.isEmpty()) "none" else "${crashes.size}, last: " + crashes[0].removePrefix("=== Crash "))
            sb.append("\n\nRecent notifications:\n")
            for (n in Diag.recentNotes(10)) sb.append("• ").append(n.pkg).append(" | ").append(n.title).append(" | ").append(n.text.take(60)).append(" | ").append(n.flags).append('\n')
            sb.append("\nLog:\n")
            for (l in Diag.recentLines(14)) sb.append(l).append('\n')
            diag.put(sb.toString().trimEnd())
        }
    }
}

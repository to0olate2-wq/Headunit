package app.drivelauncher

import android.graphics.Canvas
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Built-in navigation: search a place, see the route, then turn-by-turn on a map that turns with the car.
 * The map is the downloaded offline map where there is one, else the online map.
 */
class NavPage(private val a: MainActivity, private val portrait: Boolean) {
    val view = FrameLayout(a)
    private val map = TileMapView(a)

    // planning panel (search, results, preview)
    private val panel = a.vbox(10f)
    private val search = EditText(a)
    private val list = a.vbox(6f)
    private val listScroll = ScrollView(a)
    private val note: TextView = a.label(13f, C.MUTED, F.regular, lines = 3)
    private val mapsBtn: TextView = small("Offline maps")

    // driving panel
    private val turnBox = a.hbox(14f)
    private var markerKey = ""
    private var marker: android.graphics.Bitmap? = null
    private var camBearing = Float.NaN
    private var camAt = 0L
    private val arrow = ArrowView()
    /** Text on the next-turn panel: white on Google Maps' green. */
    private val onTurn = 0xFFFFFFFF.toInt()
    /** "Then" chip under the next-turn panel when the turn after it comes soon after (like Google Maps). */
    private val thenBox = a.hbox(8f)
    /** Under the next-turn panel: lane arrows, "Then", the route note. */
    private val underTurn = a.vbox(6f)
    private val laneBar = LaneView(a)
    private var shownLanes: List<Lanes.Lane>? = null
    private val thenArrow = ArrowView()
    private val turnDist: TextView = a.label(34f, onTurn, F.display).tnum()
    private val turnText: TextView = a.label(18f, onTurn, F.semibold, lines = 2)
    private val status: TextView = a.label(14f, C.TEXT, F.medium, lines = 2)
    private val etaBox = a.hbox(10f)
    /** Your speed (and the road's limit when known), bottom left while guiding, like Google Maps. */
    private val speedRow = a.hbox(10f)
    private val speedNum: TextView = a.label(30f, C.TEXT, F.bold).tnum()
    private val speedSign = SpeedSignView(a)
    private var shownSpeed = -1
    private var shownOver = false
    /** Arrival panel like Google Maps: minutes big and green, distance and arrival time under it. */
    private val etaMin: TextView = a.label(26f, if (C.night) 0xFF81C995.toInt() else 0xFF188038.toInt(), F.bold).tnum()
    private val etaRest: TextView = a.label(15f, C.TEXT2, F.medium).tnum()
    private val side = a.vbox(10f)
    private val muteBtn = IconBtn(a, Ic.SPEAKER, 22f)
    /** +, − and "back to me" while choosing where to go (drag the map to look around). */
    private val mapCtl = a.vbox(10f)
    private val recenter = IconBtn(a, Ic.LOCATE, 22f)
    /** While guiding: zoom chosen by the person (buttons or two fingers) until this time, then automatic again. */
    private var manualZoomUntil = 0L
    /** "Re-center" pill while guiding with a zoom the person chose (like Google Maps). */
    private val autoZoomBtn = a.hbox(8f)
    private val overviewBtn = IconBtn(a, Ic.ROUTE, 22f)

    private var preview: Dest? = null
    private var previewRoute: Route? = null
    private var busy = false
    private var overview = false
    private var shownVersion = -1
    private var lastFix = 0L

    private inner class ArrowView : View(a) {
        var m: Maneuver? = null
            set(v) { field = v; invalidate() }
        override fun onDraw(c: Canvas) { m?.let { TurnArrow.draw(c, it, width / 2f, height / 2f, width * 0.9f, onTurn) } }
    }

    private fun small(t: String): TextView = a.label(14f, C.TEXT3, F.semibold).apply {
        text = t; gravity = Gravity.CENTER; background = roundBg(C.CARD2, 12f, C.BORDER2); pad(14f, 0f); isClickable = true
    }

    private fun accentBtn(t: String, click: () -> Unit): TextView = a.label(16f, C.ON_ACCENT, F.semibold).apply {
        text = t; gravity = Gravity.CENTER; background = roundBg(C.accent, 14f); pad(22f, 0f); isClickable = true
        setOnClickListener { click() }
    }

    init {
        map.background = null
        map.showParking = false
        map.pannable = true
        map.pinchZoom = true
        map.onUserZoom = { userZoomed() }
        map.zoom = 15
        map.onPanned = { recenter.showIf(true) }
        // press and hold on the map: save that spot as your own place, or go there
        map.onLongPress = { la, lo -> if (!Guide.active) placeAt(la, lo) }
        map.googleStyle = true
        view.addView(map, flp(MATCH, MATCH))
        fun ctl(b: IconBtn, desc: String, click: () -> Unit) {
            b.contentDescription = desc; b.circle = true; b.bgColor = C.FLOAT; b.fg = C.TEXT
            b.setOnClickListener { click() }
            mapCtl.addView(b, lp(S.i(56), S.i(56)))
        }
        ctl(recenter, "Back to my position") { map.mode = 0; map.fixed = null; recenter.showIf(false) }
        ctl(IconBtn(a, Ic.PLUS, 22f), "Zoom in") { map.zoom = map.zoom + 1; userZoomed() }
        ctl(IconBtn(a, Ic.MINUS, 22f), "Zoom out") { map.zoom = map.zoom - 1; userZoomed() }
        recenter.showIf(false)
        view.addView(mapCtl, flp(WRAP, WRAP, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, S.i(14), S.i(14)) })
        autoZoomBtn.apply {
            gravity = Gravity.CENTER
            background = roundBg(C.FLOAT, 26f, C.BORDER); pad(20f, 0f); isClickable = true
            addView(IconBtn(a, Ic.LOCATE, 22f).apply { fg = C.accent; isClickable = false; isFocusable = false }, lp(S.i(30), S.i(30)))
            addView(a.label(16f, C.TEXT, F.semibold).apply { text = "Re-center" }, lp(WRAP, WRAP))
            contentDescription = "Back to automatic zoom"
            setOnClickListener { manualZoomUntil = 0L; showIf(false); update() }
            showIf(false)
        }
        view.addView(autoZoomBtn, flp(WRAP, S.i(52), Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply { setMargins(0, 0, 0, S.i(16)) })

        // ---- planning panel
        panel.background = cardBg(C.FLOAT)
        panel.pad(16f, 14f)
        val bar = a.hbox(10f)
        bar.background = roundBg(C.CARD2, 14f, C.BORDER2)
        bar.pad(12f, 0f)
        bar.addView(IconBtn(a, Ic.SEARCH, 20f).apply { isClickable = false }, lp(S.i(28), S.i(28)))
        search.hint = "Where to? Place, address or lat, lon"
        search.setHintTextColor(C.MUTED); search.setTextColor(C.TEXT)
        search.setTextSize(TypedValue.COMPLEX_UNIT_PX, S.p(17f)); search.typeface = F.medium
        search.background = null; search.setSingleLine(true); search.setPadding(0, 0, 0, 0)
        search.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        search.imeOptions = EditorInfo.IME_ACTION_SEARCH
        search.setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { runSearch(search.text.toString()); true } else false
        }
        bar.addView(search, lp(0, S.i(52), 1f))
        val go = IconBtn(a, Ic.SEND, 20f).apply { contentDescription = "Search"; setOnClickListener { runSearch(search.text.toString()) } }
        bar.addView(go, lp(S.i(40), S.i(40)))
        panel.addView(bar, lp(MATCH, S.i(56)))
        listScroll.addView(list)
        listScroll.isVerticalScrollBarEnabled = false
        panel.addView(listScroll, lp(MATCH, 0, 1f))
        val foot = a.hbox(10f)
        foot.addView(note, lp(0, WRAP, 1f))
        mapsBtn.setOnClickListener { manageMaps(a) }
        foot.addView(mapsBtn, lp(WRAP, S.i(40)))
        panel.addView(foot, lp(MATCH, WRAP))
        val pw = if (portrait) MATCH else S.i(430)
        view.addView(panel, flp(pw, if (portrait) S.i(520) else MATCH, Gravity.START or Gravity.TOP).apply { setMargins(S.i(14), S.i(14), S.i(14), S.i(14)) })

        // ---- driving: next turn at the top left (Google Maps' green banner)
        turnBox.background = roundBg(if (C.night) NAV_GREEN_NIGHT else NAV_GREEN, 18f)
        turnBox.pad(16f, 12f)
        turnBox.addView(arrow, lp(S.i(76), S.i(76)))
        val tcol = a.vbox(2f)
        tcol.addView(turnDist, lp(WRAP, WRAP))
        tcol.addView(turnText, lp(MATCH, WRAP))
        turnBox.addView(tcol, lp(0, WRAP, 1f))
        val tw = if (portrait) MATCH else S.i(470)
        view.addView(turnBox, flp(tw, WRAP, Gravity.START or Gravity.TOP).apply { setMargins(S.i(14), S.i(14), S.i(14), 0) })
        thenBox.background = roundBg(if (C.night) NAV_GREEN_DARK_NIGHT else NAV_GREEN_DARK, 14f)
        thenBox.pad(14f, 4f)
        thenBox.gravity = Gravity.CENTER_VERTICAL
        thenBox.addView(a.label(16f, 0xFFFFFFFF.toInt(), F.semibold).apply { text = "Then" }, lp(WRAP, WRAP))
        thenBox.addView(thenArrow, lp(S.i(34), S.i(34)))
        laneBar.background = roundBg(if (C.night) NAV_GREEN_DARK_NIGHT else NAV_GREEN_DARK, 14f)
        laneBar.showIf(false)
        underTurn.addView(laneBar, lp(MATCH, S.i(56)))
        underTurn.addView(thenBox, lp(WRAP, S.i(44)))
        status.background = roundBg(C.FLOAT, 12f)
        status.pad(12f, 8f)
        underTurn.addView(status, lp(MATCH, WRAP))
        view.addView(underTurn, flp(tw, WRAP, Gravity.START or Gravity.TOP).apply { setMargins(S.i(14), S.i(14 + 108), S.i(14), 0) })

        // ---- driving: arrival time at the bottom, buttons at the right
        etaBox.background = roundBg(C.FLOAT, 18f, C.BORDER)
        etaBox.pad(20f, 0f)
        etaBox.gravity = Gravity.CENTER_VERTICAL
        val etaCol = a.vbox(0f)
        etaCol.addView(etaMin.apply { includeFontPadding = false }, lp(WRAP, WRAP))
        etaCol.addView(etaRest, lp(WRAP, WRAP))
        etaBox.addView(etaCol, lp(WRAP, WRAP))
        view.addView(etaBox, flp(WRAP, S.i(76), Gravity.START or Gravity.BOTTOM).apply { setMargins(S.i(14), 0, 0, S.i(14)) })
        // speed: a rounded box with the number and km/h, the limit sign beside it
        val speedBox = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = roundBg(C.FLOAT, 18f, C.BORDER)
            addView(speedNum.apply { gravity = Gravity.CENTER; includeFontPadding = false }, lp(WRAP, WRAP))
            addView(a.label(12f, C.TEXT2, F.semibold).apply { text = "km/h"; gravity = Gravity.CENTER }, lp(WRAP, WRAP))
        }
        speedRow.gravity = Gravity.CENTER_VERTICAL
        speedRow.addView(speedBox, lp(S.i(78), S.i(78)))
        speedRow.addView(speedSign, lp(S.i(70), S.i(70)))
        view.addView(speedRow, flp(WRAP, WRAP, Gravity.START or Gravity.BOTTOM).apply { setMargins(S.i(14), 0, 0, S.i(14 + 76 + 10)) })
        fun sideBtn(b: IconBtn, desc: String, click: () -> Unit) {
            b.contentDescription = desc; b.circle = true; b.bgColor = C.FLOAT; b.fg = C.TEXT
            b.setOnClickListener { click(); update() }
            side.addView(b, lp(S.i(60), S.i(60)))
        }
        sideBtn(IconBtn(a, Ic.CLOSE, 22f), "Stop navigation") { a.confirm("Stop navigation?", "") { Guide.stop(); preview = null; update() } }
        sideBtn(muteBtn, "Voice on or off") { Guide.muted = !Guide.muted; if (Guide.muted) Speaker.stop() }
        sideBtn(overviewBtn, "Whole route") { overview = !overview }
        sideBtn(IconBtn(a, Ic.PIN, 22f), "Go somewhere else") {
            a.confirm("Go somewhere else?", "This stops the current route.") { overview = false; Guide.stop(); showPlaces(); update() }
        }
        view.addView(side, flp(WRAP, WRAP, Gravity.END or Gravity.CENTER_VERTICAL).apply { setMargins(0, 0, S.i(14), 0) })
        showPlaces()
        update()
    }

    // ---------------------------------------------------------------- planning

    private fun hideKeyboard() {
        try { a.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0) } catch (_: Exception) {}
        search.clearFocus()
    }

    private fun header(t: String) = list.addView(a.caption(t), lp(MATCH, S.i(30)).apply { topMargin = S.i(4) })

    private fun row(ic: Ic, title: String, detail: String, hold: (() -> Unit)? = null, click: () -> Unit) {
        val r = a.hbox(12f)
        r.background = roundBg(C.CARD2, 12f)
        r.pad(12f, 8f)
        r.isClickable = true
        r.setOnClickListener { click() }
        if (hold != null) r.setOnLongClickListener { hold(); true }
        r.addView(IconBtn(a, ic, 20f).apply { isClickable = false; circle = true; bgColor = C.CARD; fg = C.accent }, lp(S.i(40), S.i(40)))
        val col = a.vbox(2f)
        col.addView(a.label(16f, C.TEXT, F.semibold).apply { text = title }, lp(MATCH, WRAP))
        if (detail.isNotEmpty()) col.addView(a.label(13f, C.TEXT2, F.regular).apply { text = detail }, lp(MATCH, WRAP))
        r.addView(col, lp(0, WRAP, 1f))
        list.addView(r, lp(MATCH, WRAP))
    }

    private fun away(lat: Double, lon: Double): String =
        if (Gps.lat.isNaN() || Gps.lat == 0.0) "" else Words.distance(Geo.dist(Gps.lat, Gps.lon, lat, lon)) + " away"

    /** Saved places and "nearby" searches. */
    fun showPlaces() {
        preview = null; previewRoute = null
        map.route = null; map.mark = null; map.mode = 0; map.fixed = null
        recenter.showIf(false)
        list.removeAllViews()
        header("Your places")
        for (p in Places.saved()) {
            if (!p.isSet) { row(Places.icon(p.icon), p.name, "Not set — tap to add") { Places.edit(a, p, null) }; continue }
            row(Places.icon(p.icon), p.name, if (p.hasSpot) listOf(away(p.lat, p.lon), p.query).filter { it.isNotEmpty() }.joinToString(" · ") else p.query,
                hold = { Places.edit(a, p, null) }) {
                if (p.hasSpot) choose(Dest(p.name, p.query, p.lat, p.lon)) else runSearch(p.query, pickFirst = true, forPlace = p)
            }
        }
        row(Ic.PLUS, "Add a place", "Or press and hold on the map") {
            Toast.makeText(a, "Press and hold the spot on the map", Toast.LENGTH_LONG).show()
        }
        val rec = Recents.list(Prefs.recents).take(5)
        if (rec.isNotEmpty()) {
            header("Recent")
            for (d in rec) row(Ic.PIN, d.name, listOf(away(d.lat, d.lon), d.detail).filter { it.isNotEmpty() }.joinToString(" · ")) { choose(d) }
        }
        header("Nearby")
        for (p in Places.NEARBY) row(Places.icon(p.icon), p.name, "Search near you") { runSearch(p.query) }
        refreshNote()
    }

    private fun refreshNote() {
        val files = OfflineMaps.files(a)
        val prog = OfflineMaps.progress(a)
        note.put(when {
            prog.isNotEmpty() -> "Downloading " + prog.joinToString("; ")
            files.isEmpty() -> "No offline map yet: the map needs internet. Download your country's map for offline use."
            !Gps.lat.isNaN() && !OfflineMaps.covers(Gps.lat, Gps.lon) -> "Your offline map doesn't cover where you are."
            else -> "Offline map: " + files.joinToString { it.name.removeSuffix(".map") }
        })
    }

    fun searchFor(q: String) { search.setText(q); runSearch(q) }

    /** A spot chosen on the map: name it and save it (found by search without internet), or go there now. */
    private fun placeAt(la: Double, lo: Double) {
        map.mark = doubleArrayOf(la, lo)
        val box = android.widget.LinearLayout(a).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
        val name = android.widget.EditText(a).apply {
            hint = "Name (for example: Mediclinic Al Jowhara)"
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        box.addView(name)
        box.addView(TextView(a).apply {
            text = "%.5f, %.5f".format(java.util.Locale.US, la, lo) + (away(la, lo).let { if (it.isEmpty()) "" else " · $it" })
            setPadding(0, 16, 0, 0)
        })
        a.dialog().setTitle("This spot").setView(box)
            .setPositiveButton("Save place") { _, _ ->
                val n = name.text.toString().trim().ifEmpty { "My place" }
                Places.addSpot(n, la, lo)
                Toast.makeText(a, "Saved: $n. Search for it any time, also without internet.", Toast.LENGTH_LONG).show()
                map.mark = null
                showPlaces()
            }
            .setNeutralButton("Go there") { _, _ ->
                val n = name.text.toString().trim().ifEmpty { "Dropped pin" }
                choose(Dest(n, "%.5f, %.5f".format(java.util.Locale.US, la, lo), la, lo))
            }
            .setNegativeButton("Cancel") { _, _ -> map.mark = null }
            .setOnCancelListener { map.mark = null }
            .show()
    }

    /** Saved places with a known spot: searchable without internet. */
    private fun savedSpots(): List<Dest> =
        Places.saved().filter { it.hasSpot }.map { Dest(it.name, it.query, it.lat, it.lon) }

    private fun runSearch(q: String, pickFirst: Boolean = false, forPlace: Place? = null) {
        val text = q.trim()
        if (text.isEmpty() || busy) return
        hideKeyboard()
        busy = true
        list.removeAllViews()
        header("Searching “$text”…")
        val la = Gps.lat; val lo = Gps.lon
        Thread {
            val res = try { Result.success(NavNet.search(text, la, lo)) } catch (e: Exception) { Result.failure(e) }
            // no internet: the prebuilt index on the unit can still find any street or place
            val poi = if (res.isFailure) try { PoiSearch.search(a, text, la, lo) } catch (e: Exception) { Diag.log("poi: ${e.message}"); emptyList() } else emptyList()
            a.runOnUiThread {
                busy = false
                list.removeAllViews()
                val hits = res.getOrNull()
                when {
                    hits == null -> {
                        // no internet: saved places and recent destinations, then the offline search index
                        val off = OfflineSearch.search(text, savedSpots(), Recents.list(Prefs.recents), Gps.lat, Gps.lon)
                        if (off.isNotEmpty() || poi.isNotEmpty()) {
                            if (off.isNotEmpty()) {
                                header("Saved and recent places (no internet)")
                                for (h in off) row(Ic.PIN, h.name, listOf(away(h.lat, h.lon), h.detail).filter { it.isNotEmpty() }.joinToString(" · ")) { choose(h) }
                            }
                            if (poi.isNotEmpty()) {
                                header("On the offline map (no internet)")
                                for (h in poi) row(Ic.PIN, h.name, listOf(away(h.lat, h.lon), h.detail).filter { it.isNotEmpty() }.joinToString(" · ")) { choose(h) }
                            }
                            row(Ic.BACK, "Back to your places", "") { showPlaces() }
                        } else {
                            header("Search needs internet")
                            row(Ic.CLOSE, "Couldn't search", res.exceptionOrNull()?.message ?: "") { showPlaces() }
                        }
                    }
                    hits.isEmpty() -> { header("Nothing found for “$text”"); row(Ic.BACK, "Back", "") { showPlaces() } }
                    pickFirst -> {
                        val h = hits[0]
                        // remember where this saved place is, so it works without internet next time
                        forPlace?.let { Places.setSpot(it, h.lat, h.lon) }
                        choose(h)
                    }
                    else -> {
                        // your own places first (they may not be on any map)
                        val mine = OfflineSearch.search(text, savedSpots(), emptyList(), Gps.lat, Gps.lon)
                        if (mine.isNotEmpty()) {
                            header("Your places")
                            for (h in mine) row(Ic.STAR, h.name, listOf(away(h.lat, h.lon), h.detail).filter { it.isNotEmpty() }.joinToString(" · ")) { choose(h) }
                        }
                        header("Results")
                        for (h in hits) row(Ic.PIN, h.name, listOf(away(h.lat, h.lon), h.detail).filter { it.isNotEmpty() }.joinToString(" · ")) { choose(h) }
                        row(Ic.BACK, "Back to your places", "") { showPlaces() }
                    }
                }
            }
        }.start()
    }

    /** Work out the route to [d] and show it before starting. */
    fun choose(d: Dest) {
        if (Gps.lat.isNaN() || Gps.lat == 0.0) { Toast.makeText(a, "Waiting for the GPS position…", Toast.LENGTH_SHORT).show(); return }
        if (busy) return
        busy = true
        preview = d
        list.removeAllViews()
        header("Finding the route…")
        row(Ic.PIN, d.name, d.detail) {}
        map.fixed = doubleArrayOf(d.lat, d.lon); map.mode = 2; map.zoom = 15
        recenter.showIf(true)
        val la = Gps.lat; val lo = Gps.lon; val br = if (Gps.speedKmh > 6f) Gps.bearing else null
        Thread {
            var why = ""
            val r = try { NavNet.route(la, lo, br, d.lat, d.lon) } catch (e: Exception) {
                why = e.message ?: ""
                try { OfflineRoute.route(la, lo, d.lat, d.lon) } catch (e2: Exception) { why = "No internet, and ${e2.message}"; null }
            }
            a.runOnUiThread {
                busy = false
                if (preview !== d) return@runOnUiThread
                list.removeAllViews()
                if (r == null) { header("No route"); row(Ic.CLOSE, "Couldn't find a route", why) { showPlaces() }; return@runOnUiThread }
                previewRoute = r
                map.route = r.points; map.mode = 1
                recenter.showIf(true)
                header("Route")
                row(Ic.PIN, d.name, d.detail) {}
                list.addView(a.label(26f, C.TEXT, F.display).apply { text = "${Words.duration(r.seconds)} · ${Words.distance(r.meters)}" }.tnum(), lp(MATCH, WRAP))
                list.addView(a.label(14f, C.TEXT2, F.regular, lines = 3).apply {
                    text = when (r.source) {
                        "tomtom" -> "With live traffic (TomTom)."
                        "offline" -> "Rough route from your offline map (no internet). Check the road signs."
                        else -> "No live traffic. Voice directions in English."
                    }
                }, lp(MATCH, WRAP))
                val btns = a.hbox(10f)
                btns.addView(accentBtn("Start") { Guide.start(a, d, r); overview = false; update() }, lp(0, S.i(54), 1f))
                btns.addView(small("Back").apply { setOnClickListener { showPlaces() } }, lp(S.i(110), S.i(54)))
                list.addView(btns, lp(MATCH, WRAP).apply { topMargin = S.i(8) })
            }
        }.start()
    }

    // ---------------------------------------------------------------- update

    fun update() {
        val driving = Guide.active
        panel.showIf(!driving)
        // zoom buttons stay while guiding (Google: pinch); "back to my position" only when not guiding
        mapCtl.showIf(true)
        if (driving) recenter.showIf(false)
        if (!driving) autoZoomBtn.showIf(false)
        map.pannable = !driving
        turnBox.showIf(driving)
        if (!driving) { thenBox.showIf(false); laneBar.showIf(false); shownLanes = null }
        etaBox.showIf(driving)
        speedRow.showIf(driving)
        if (driving) {
            val kmh = (if (Gps.fresh) Gps.speedKmh else Obd.v("speed") ?: 0f).roundToIntSafe()
            val over = SpeedAlert.overRoad
            if (kmh != shownSpeed || over != shownOver) {
                shownSpeed = kmh; shownOver = over
                speedNum.text = kmh.toString()
                speedNum.setTextColor(if (over) 0xFFD93025.toInt() else C.TEXT)
            }
            speedSign.update()
        }
        side.showIf(driving)
        if (!Prefs.navCar) { map.marker = null; markerKey = "" }
        run {
            if (!Prefs.navCar) return@run
            val c = if (Prefs.carColor in CarArt.COLORS) Prefs.carColor else "silver"
            if (c != markerKey) {
                markerKey = c
                marker = try { a.assets.open("car/s3/rear_$c.webp").use { android.graphics.BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }
            }
            map.marker = marker
        }
        run {
            if (driving && !overview && !Guide.snapLat.isNaN()) { map.routeFrom = Guide.seg + 1; map.routeHead = doubleArrayOf(Guide.snapLat, Guide.snapLon) }
            else { map.routeFrom = 0; map.routeHead = null }
        }
        if (driving && !overview && !Guide.roadBearing.isNaN() && !Guide.snapLat.isNaN()) {
            // road straight up: turn toward the road direction a little at a time, car on the route line
            val now = android.os.SystemClock.elapsedRealtime()
            val tgt = Guide.roadBearing.toDouble()
            if (camBearing.isNaN() || now - camAt > 5000) camBearing = tgt.toFloat()
            else {
                val dt = ((now - camAt) / 1000f).coerceIn(0f, 1f)
                val d = Geo.turn(camBearing.toDouble(), tgt)
                val step = (60f * dt).coerceAtLeast(0.5f)
                camBearing = ((camBearing + d.coerceIn(-step.toDouble(), step.toDouble()) + 360.0) % 360.0).toFloat()
            }
            camAt = now
            // the map moves the car along the route itself every frame (smooth at any speed, like Google Maps)
            val r = Guide.route
            if (r != null && Motion.on) map.followRoute(r.points, r.cum, Guide.done, Gps.speedKmh / 3.6f, Guide.doneAt)
            else map.setPosition(Guide.snapLat, Guide.snapLon, camBearing)
        } else {
            camBearing = Float.NaN
            map.stopFollow()
            if (!Gps.lat.isNaN()) map.setPosition(Gps.lat, Gps.lon, Gps.bearing)
        }
        if (!driving) {
            // following the car with no route: Google's driving view (tilted, road ahead up); flat while looking around
            val follow = map.mode == 0 && preview == null
            map.headingUp = true
            map.tilt = if (follow && Prefs.mapTilt) 45f else 0f
            map.carAt = if (follow) (if (portrait) 0.72f else 0.75f) else 0.66f
            if (Gps.lastFix != lastFix) { lastFix = Gps.lastFix; if (preview == null) refreshNote() }
            status.showIf(false)
            return
        }
        val r = Guide.route ?: return
        val m = r.maneuvers.getOrNull(Guide.next)
        if (Guide.version != shownVersion) {
            shownVersion = Guide.version
            arrow.m = m
            turnDist.put(if (Guide.status == "Arrived") "Arrived" else Words.distance(Guide.toNext))
            turnText.put(if (Guide.status == "Arrived") (Guide.dest?.name ?: "") else m?.let { Words.instruction(it) } ?: "")
            val secs = Guide.remainingSeconds()
            etaMin.put(Words.duration(secs))
            etaRest.put("${Words.distance(Guide.remaining())} · ${Fmt.time(System.currentTimeMillis() + (secs * 1000).toLong())}")
            status.put(Guide.status)
            status.showIf(Guide.status.isNotEmpty() && Guide.status != "Arrived")
            map.route = r.points
            map.mark = m?.takeIf { it.type != "arrive" && it.type != "depart" }?.let { doubleArrayOf(it.lat, it.lon) }
            val then = thenAfter(r, Guide.next)
            thenArrow.m = then
            thenBox.showIf(then != null && Guide.status != "Arrived")
        }
        // lanes for the next turn, from 600 m before it (when the offline file has them for that road)
        val lanes = if (Guide.status != "Arrived" && (Guide.toNext < 600.0 || Lanes.forTest != null)) Lanes.forNext(a) else null
        if (lanes !== shownLanes) {
            shownLanes = lanes
            laneBar.lanes = lanes ?: emptyList()
            laneBar.showIf(lanes != null)
        }
        muteBtn.alpha = if (Guide.muted) 0.45f else 1f
        overviewBtn.fg = if (overview) C.accent else C.TEXT
        overviewBtn.invalidate()
        if (overview) { map.mode = 1; map.headingUp = false; map.tilt = 0f }
        else {
            map.mode = 0; map.headingUp = true; map.tilt = if (Prefs.mapTilt) 45f else 0f; map.carAt = if (portrait) 0.72f else 0.75f
            // like Google Maps: smoothly farther out at speed, closer in as a turn comes up
            val auto = navZoom(Gps.speedKmh, Guide.toNext)
            val manual = android.os.SystemClock.elapsedRealtime() < manualZoomUntil
            if (!manual) map.zoomTarget = auto
            autoZoomBtn.showIf(manual)
        }
        map.invalidate()
    }

    private fun Float.roundToIntSafe() = if (isNaN() || this < 0f) 0 else Math.round(this)

    /** The person zoomed: while guiding keep their zoom for 20 s after the last touch (then automatic again). */
    private fun userZoomed() {
        if (!Guide.active) return
        manualZoomUntil = android.os.SystemClock.elapsedRealtime() + 20_000
        autoZoomBtn.showIf(true)
    }

    private var zSpeed = Float.NaN

    /**
     * Guidance zoom (between whole levels): 17.3 in town, out to 15.3 at 120 km/h (speed smoothed so
     * the map doesn't pump), and back in over the last 400 m before a turn so the turn is clear.
     */
    private fun navZoom(kmh: Float, toNext: Double): Float {
        zSpeed = if (zSpeed.isNaN()) kmh else zSpeed + (kmh - zSpeed) * 0.15f
        val bySpeed = 17.3f - ((zSpeed - 30f) / 90f).coerceIn(0f, 1f) * 2.0f
        val near = ((400.0 - toNext) / 300.0).coerceIn(0.0, 1.0).toFloat()
        return kotlin.math.max(bySpeed, bySpeed + (17.3f - bySpeed) * near)
    }

    /** The turn after the next one, when it follows within 400 m (Google Maps shows it as "Then"). */
    private fun thenAfter(r: Route, next: Int): Maneuver? {
        val m = r.maneuvers.getOrNull(next) ?: return null
        val t = r.maneuvers.getOrNull(next + 1) ?: return null
        if (t.type == "depart" || t.type == "continue") return null
        return t.takeIf { it.at - m.at in 0.0..400.0 }
    }

    companion object {
        private val NAV_GREEN = 0xFF0B8043.toInt()
        private val NAV_GREEN_DARK = 0xFF066A35.toInt()
        private val NAV_GREEN_NIGHT = 0xFF146C43.toInt()
        private val NAV_GREEN_DARK_NIGHT = 0xFF0D5434.toInt()

        /** Offline maps: what's downloaded, downloads in progress, and download another one. */
        fun manageMaps(a: MainActivity) {
            OfflineMaps.load(a)
            val files = OfflineMaps.files(a)
            val prog = OfflineMaps.progress(a)
            val items = ArrayList<Pair<String, () -> Unit>>()
            items.add("Download a map…" to { pickMap(a, "") })
            items.add("Import search index…" to { a.pickPoiImport() })
            for (f in files) items.add("Delete ${f.name.removeSuffix(".map")} (${OfflineMaps.sizeText(f)})" to {
                a.confirm("Delete this map?", f.name) { OfflineMaps.delete(a, f); a.rebuild() }
            })
            val msg = buildString {
                append(if (files.isEmpty()) "No maps downloaded yet." else "Downloaded: " + files.joinToString { it.name.removeSuffix(".map") })
                if (prog.isNotEmpty()) append("\nDownloading: " + prog.joinToString("; "))
                val poi = PoiSearch.info(a)
                append(if (poi.isEmpty()) "\nNo search index yet: finding any street or place without internet needs poi.db (see tools/build-poi-index.py)."
                else "\nSearch index: $poi")
                append("\nMaps are from OpenStreetMap (free). Big files: use Wi-Fi.")
            }
            a.dialog().setTitle("Offline maps").setMessage(msg).setPositiveButton("Close", null)
                .setNegativeButton(items[0].first) { _, _ -> items[0].second() }
                .setNeutralButton("Import index…") { _, _ -> items[1].second() }
                .apply { if (items.size > 2) setNeutralButton("More…") { _, _ ->
                    a.dialog().setTitle("Offline maps").setItems(items.drop(1).map { it.first }.toTypedArray()) { _, i -> items[i + 1].second() }.show()
                } }
                .show()
        }

        private fun pickMap(a: MainActivity, path: String) {
            Toast.makeText(a, "Loading the list of maps…", Toast.LENGTH_SHORT).show()
            Thread {
                val res = try { Result.success(OfflineMaps.list(path)) } catch (e: Exception) { Result.failure(e) }
                a.runOnUiThread {
                    val l = res.getOrNull()
                    if (l == null || l.isEmpty()) {
                        Toast.makeText(a, "Couldn't load the list of maps (${res.exceptionOrNull()?.message ?: "empty"}). Check the internet.", Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    val names = l.map { if (it.isDir) it.label + "  ›" else "${it.label}  ·  ${it.size}" }
                    a.dialog().setTitle(if (path.isEmpty()) "Choose a region" else path.trimEnd('/').substringAfterLast('/').replaceFirstChar { it.uppercase() })
                        .setItems(names.toTypedArray()) { _, i ->
                            val e = l[i]
                            if (e.isDir) pickMap(a, e.path)
                            else a.confirm("Download ${e.label}?", "${e.size}. It downloads in the background (shown in the notifications) and is used as soon as it's done.") {
                                try { OfflineMaps.download(a, e); Toast.makeText(a, "Downloading ${e.label}…", Toast.LENGTH_LONG).show() }
                                catch (x: Exception) { Toast.makeText(a, "Couldn't start the download: ${x.message}", Toast.LENGTH_LONG).show() }
                            }
                        }.setNegativeButton("Cancel", null).show()
                }
            }.start()
        }
    }
}

package app.drivelauncher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Starts the real launcher in a simulated Android device, fills it with sample
 * data and saves a picture of every screen into build/screens. Catches start-up
 * crashes and layout problems before anything is installed on the car.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {

    private val pagesJson = """[{"layout":"classic","cards":["speed","trip","road","gauges","map","media"]},""" +
        """{"layout":"map","cards":["speed","media","map"]},""" +
        """{"layout":"grid","cards":["clock","compass","car","logo"]}]"""
    private val glassJson = """[{"layout":"aurora","cards":["hero","nav","media"]},""" +
        """{"layout":"map","cards":["speed","media","map"]},""" +
        """{"layout":"grid","cards":["clock","places","car","stats"]}]"""

    private fun sample(act: MainActivity) {
        Obd.stop()
        Gps.permission = true
        Gps.speedKmh = 42f
        Gps.lastFix = SystemClock.elapsedRealtime()
        Gps.lat = 13.7466
        Gps.lon = 100.5393
        Gps.bearing = 45f
        Gps.alt = 12.0
        Gps.accuracy = 4f
        Gps.satsUsed = 9
        Gps.satsSeen = 14
        Gps.tripMeters = 4300.0
        Gps.tripMovingMs = 12 * 60_000L
        Gps.tripMaxKmh = 88f
        Gps.tripStart = System.currentTimeMillis() - 15 * 60_000L
        Obd.state = Obd.State.CONNECTED
        Obd.adapterName = "OBDII"
        Obd.detail = "Connected"
        mapOf("rpm" to 3053f, "speed" to 42f, "coolant" to 88f, "throttle" to 18f, "volt" to 13.4f, "map" to 115f,
            "maf" to 13.1f, "iat" to 34f, "load" to 42f, "fuel" to 64f).forEach { (k, v) -> Obd.values[k] = v }
        Obd.mil = true
        Obd.dtcStored = listOf("P0133", "P0442")
        Obd.dtcPending = listOf("P0171")
        Obd.dtcAt = System.currentTimeMillis()
        Obd.dtcStatus = "2 stored, 1 pending"
        NavHub.active = true
        NavHub.title = "300 m"
        NavHub.text = "Turn right onto Sukhumvit Rd"
        NavHub.sub = "18 min · 9.2 km · ETA 9:23 PM"
        NavHub.pkg = "com.google.android.apps.maps"
        NavHub.version++
        Prefs.speedLimit = 0
        RoadLimit.setForTest(60, "Sukhumvit Rd")
        SpeedAlert.check(act)
        MediaHub.showForTest(Track("Midnight Ring Road", "The Low Beams", "com.zjinnova.zlink", null,
            236_000L, 145_000L, SystemClock.elapsedRealtime(), true, 1f, "notification"))
        Radio.setForTest(104_400, Radio.Band.FM, "Dubai Eye 103.8", "Now playing: The Low Beams", true)
        Radio.savePreset(Radio.Band.FM, 0, Radio.Preset(90_500, "Quran Kareem"))
        Radio.savePreset(Radio.Band.FM, 1, Radio.Preset(92_000, "Dubai 92"))
        Radio.savePreset(Radio.Band.FM, 2, Radio.Preset(104_400, "Dubai Eye"))
        Radio.savePreset(Radio.Band.FM, 3, Radio.Preset(99_300, ""))
        Odometer.set(84_250.0)
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val route = listOf(doubleArrayOf(13.7466, 100.5393), doubleArrayOf(13.7440, 100.5480), doubleArrayOf(13.7380, 100.5600),
            doubleArrayOf(13.7300, 100.5690), doubleArrayOf(13.7230, 100.5800))
        Trips.addForTest(TripRecord(now - 2 * 3_600_000L, now - 2 * 3_600_000L + 27 * 60_000L, 12_400.0, 24 * 60_000L, 74f,
            13.7466, 100.5393, 13.7230, 100.5800, 1.1, hardBrakes = 2, hardAccels = 1, speedingS = 60), route)
        Trips.addForTest(TripRecord(now - day - 5 * 3_600_000L, now - day - 5 * 3_600_000L + 41 * 60_000L, 23_900.0, 36 * 60_000L, 96f,
            13.7230, 100.5800, 13.7466, 100.5393, 2.0), route.reversed())
        FuelLog.add(FuelEntry(now - 20 * day, 42.0, 1470.0, 83_100.0, true))
        FuelLog.add(FuelEntry(now - 9 * day, 38.5, 1386.0, 83_690.0, true))
        FuelLog.add(FuelEntry(now - 2 * day, 20.0, 730.0, 84_050.0, false))
        ServiceLog.list()[0].lastKm = 74_700.0
        ServiceLog.save()
        Parking.save(13.7472, 100.5401, now - 40 * 60_000L)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun save(act: MainActivity, name: String) {
        idle()
        val v = act.window.decorView
        assertTrue("window has no size", v.width > 0 && v.height > 0)
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        val dir = File("build/screens").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Draw a view that is not in a window (the floating pill) into a PNG. */
    private fun saveView(v: View, name: String) {
        v.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val bmp = Bitmap.createBitmap(v.measuredWidth + 40, v.measuredHeight + 40, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(0xFF39424E.toInt()); c.translate(20f, 20f); v.draw(c)
        val dir = File("build/screens").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun findScroll(v: View): ScrollView? {
        if (v is ScrollView && v.isShown) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findScroll(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun shoot(name: String, full: Boolean) {
        Motion.allowed = false // no half-finished animations in the pictures
        val app = RuntimeEnvironment.getApplication()
        Prefs.init(app)
        Prefs.obdMode = "off"
        Prefs.saverMin = 0       // the saver is shown on purpose below
        Prefs.autoUpdate = false // no real update checks from the tests
        Prefs.sb("setupDone", true) // the guide is shown on purpose below
        Prefs.theme = "night"
        Prefs.skin = Skin.GLASS
        Prefs.pages = glassJson
        val ctrl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = ctrl.get()
        Obd.stop()
        Thread.sleep(500)
        sample(act)
        act.rebuild()
        idle()
        // ---- Aurora Glass (default theme)
        act.showHome(1)
        Thread.sleep(5000); idle()
        SystemClock.sleep(9000) // let map tiles download and failed ones retry
        act.showHome(1); Thread.sleep(3000)
        Gps.lastFix = SystemClock.elapsedRealtime()
        save(act, "$name-glass-home2")
        act.showHome(0); save(act, "$name-glass-home1")
        CarArt.Mode.force = false; act.showHome(0); save(act, "$name-glass-parked")
        act.showSaver(); save(act, "$name-saver"); act.hideSaver()
        act.showSetup(); save(act, "$name-setup"); act.closeSetup()
        // built-in navigation: search screen, then driving with a route
        act.show(MainActivity.Page.NAV); save(act, "$name-nav-search")
        run {
            val la = Gps.lat.takeIf { !it.isNaN() } ?: 13.7563; val lo = Gps.lon.takeIf { !it.isNaN() } ?: 100.5018
            val pts = ArrayList<DoubleArray>()
            for (i in 0..12) pts.add(doubleArrayOf(la, lo + i * 0.0009))
            for (i in 1..12) pts.add(doubleArrayOf(la - i * 0.0009, lo + 12 * 0.0009))
            val r = Route(pts, listOf(Maneuver(la, lo, "depart", "", 0, "Sukhumvit Road"),
                Maneuver(la, lo + 12 * 0.0009, "turn", "right", 0, "Soi Asok"),
                Maneuver(pts.last()[0], pts.last()[1], "arrive", "", 0, "")), 2600.0, 420.0, "online")
            Guide.setForTest(act, Dest("Central Embassy", "Ploenchit Road", pts.last()[0], pts.last()[1]), r, 700.0)
            act.show(MainActivity.Page.NAV); save(act, "$name-nav-driving")
            act.showHome(0); save(act, "$name-nav-home")
            Guide.stop()
        }
        Prefs.si("crashUnseen", 1); Crash.announce(act); act.showHome(0); save(act, "$name-crash-banner"); Notices.clear("crash")
        // update banner (shown only while parked)
        Updater.parse(org.json.JSONObject("""{"tag_name":"build-99999","name":"Drive Launcher 0.6.99999","body":"New premium car with driving and parked looks\n\n- more","assets":[{"name":"DriveLauncher.apk","browser_download_url":"https://example.invalid/DriveLauncher.apk"}]}"""))
        Updater.tick(act); act.showHome(0); save(act, "$name-update-banner")
        Updater.parse(org.json.JSONObject("""{"tag_name":"build-0","assets":[]}"""))
        Updater.tick(act); act.showHome(0); idle()
        CarArt.Mode.force = null
        act.showHome(2); save(act, "$name-glass-home3")
        act.show(MainActivity.Page.TELEMETRY); save(act, "$name-glass-telemetry")
        if (full) {
            for ((i, t) in listOf("trips", "fuel", "service", "engine", "parking").withIndex()) {
                act.showCarTab(i)
                if (t == "parking") Thread.sleep(2500)
                save(act, "$name-glass-car-$t")
            }
            act.show(MainActivity.Page.SOURCES); save(act, "$name-glass-settings")
            findScroll(act.window.decorView)?.let { sv ->
                sv.scrollTo(0, 620); save(act, "$name-glass-settings-look")
                sv.scrollTo(0, 1100); save(act, "$name-glass-settings2")
                sv.scrollTo(0, 100_000); save(act, "$name-glass-settings3")
                sv.scrollTo(0, sv.scrollY - (sv.height * 0.8f).toInt()); save(act, "$name-glass-settings-backup")
            }
            act.show(MainActivity.Page.APPS); save(act, "$name-glass-apps")
            Prefs.theme = "day"
            act.applyTheme()
            act.showHome(0); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-glass-day-home1")
            CarArt.Mode.force = false; act.showHome(0); save(act, "$name-glass-day-parked")
            act.showSaver(); save(act, "$name-saver-day"); act.hideSaver(); CarArt.Mode.force = null
            act.showHome(1); Thread.sleep(2500); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-glass-day-home2")
            act.showCarTab(1); save(act, "$name-glass-day-car-fuel")
            Prefs.theme = "night"
            Prefs.background = "stars"
            act.applyTheme()
            act.showHome(0); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-glass-stars-home1")
            Prefs.background = "plain"
        }
        // ---- phone, messages, banners, live wallpapers, floating pill
        Prefs.phoneFavs = """[{"name":"Mom","number":"0812345678"},{"name":"Nok","number":"0898765432"},{"name":"Office","number":"021234567"}]"""
        MessageHub.addForTest(MessageHub.Msg("jp.naver.line.android", "LINE", "Nok", "Are you close? We're at the cafe already.",
            System.currentTimeMillis() - 120_000, "k1", null, false))
        MessageHub.addForTest(MessageHub.Msg("com.whatsapp", "WhatsApp", "Office", "The meeting moved to 3 PM.",
            System.currentTimeMillis() - 60_000, "k2", null, false))
        Prefs.pages = """[{"layout":"grid","cards":["phone","messages","clock","places"]}]"""
        act.rebuild()
        act.showHome(0); save(act, "$name-glass-comms")
        PhoneHub.setCallForTest("Mom")
        act.showHome(0); save(act, "$name-glass-call")
        PhoneHub.setCallForTest(null)
        BreakReminder.remind(act, 125)
        act.showHome(0); save(act, "$name-break-banner")
        Notices.clear("break")
        if (full) {
            for (bg in listOf("city", "rain", "highway")) {
                Prefs.background = bg
                Prefs.pages = glassJson
                act.rebuild(); act.showHome(0); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-glass-live-$bg")
            }
            Prefs.background = "plain"
            saveView(FloatPanel(act, 1f).apply { Prefs.bubble = true; update(true, true, true) }, "$name-floating-pill")
        }
        Prefs.pages = glassJson
        // ---- Carbon Sport (standard pages of the theme)
        Prefs.skin = Skin.SPORT
        Prefs.pages = ""
        act.rebuild()
        act.showHome(0); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-sport-home1")
        act.showHome(1); Thread.sleep(2500); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-sport-home2")
        act.showHome(2); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-sport-home3")
        if (full) {
            act.show(MainActivity.Page.TELEMETRY); save(act, "$name-sport-telemetry")
            act.showCarTab(2); save(act, "$name-sport-car-service")
            act.show(MainActivity.Page.SOURCES); save(act, "$name-sport-settings")
            Prefs.theme = "day"
            act.applyTheme()
            act.showHome(0); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-sport-day-home1")
            Prefs.theme = "night"
        }
        // ---- Neon Night and Luxury (standard pages of each theme)
        for (sk in listOf(Skin.NEON, Skin.LUX)) {
            Prefs.skin = sk
            Prefs.pages = ""
            act.rebuild()
            act.showHome(0); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-$sk-home1")
            act.showHome(1); Thread.sleep(1500); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-$sk-home2")
            if (full) {
                act.show(MainActivity.Page.TELEMETRY); save(act, "$name-$sk-telemetry")
                act.show(MainActivity.Page.SOURCES); save(act, "$name-$sk-settings")
                act.showCarTab(0); save(act, "$name-$sk-car-trips")
                Prefs.theme = "day"
                act.applyTheme()
                act.showHome(0); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-$sk-day-home1")
                CarArt.Mode.force = false; act.showHome(0); save(act, "$name-$sk-day-parked"); CarArt.Mode.force = null
                Prefs.theme = "night"
                act.applyTheme()
            }
        }
        // ---- Classic
        Prefs.skin = Skin.CLASSIC
        Prefs.pages = pagesJson
        act.rebuild()
        act.showHome(0); Thread.sleep(1500); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-classic-home1")
        if (full) { act.showHome(2); save(act, "$name-classic-home3") }
        val navShots = { sk: String ->
        act.show(MainActivity.Page.NAV); save(act, "$name-$sk-nav-search")
        run {
            val la = Gps.lat.takeIf { !it.isNaN() } ?: 13.7563; val lo = Gps.lon.takeIf { !it.isNaN() } ?: 100.5018
            val pts = ArrayList<DoubleArray>()
            for (i in 0..12) pts.add(doubleArrayOf(la, lo + i * 0.0009))
            for (i in 1..12) pts.add(doubleArrayOf(la - i * 0.0009, lo + 12 * 0.0009))
            val r = Route(pts, listOf(Maneuver(la, lo, "depart", "", 0, "Sukhumvit Road"),
                Maneuver(la, lo + 12 * 0.0009, "turn", "right", 0, "Soi Asok"),
                Maneuver(pts.last()[0], pts.last()[1], "arrive", "", 0, "")), 2600.0, 420.0, "online")
            Guide.setForTest(act, Dest("Central Embassy", "Ploenchit Road", pts.last()[0], pts.last()[1]), r, 700.0)
            act.show(MainActivity.Page.NAV); save(act, "$name-$sk-nav-driving")
            Prefs.navCar = true; Prefs.plateText = "ABC 1234"; act.show(MainActivity.Page.NAV); save(act, "$name-$sk-nav-plate"); Prefs.plateText = ""; Prefs.navCar = false
            Prefs.mapTilt = false; act.show(MainActivity.Page.NAV); save(act, "$name-$sk-nav-flat"); Prefs.mapTilt = true
            act.showHome(0); save(act, "$name-$sk-nav-home")
            Guide.stop()
        }
        }
        // ---- Tesla (default theme): home with the radio card, the Radio screen, settings
        Prefs.skin = Skin.TESLA
        Prefs.pages = "" // the theme's standard pages: hero + radio + music
        act.rebuild()
        act.showHome(0); Thread.sleep(1500); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-tesla-home1")
        act.showHome(1); Thread.sleep(1500); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-tesla-home2")
        act.show(MainActivity.Page.RADIO); save(act, "$name-tesla-radio")
        run {
            val spm = org.robolectric.Shadows.shadowOf(act.packageManager)
            val li = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            for (n in listOf("Maps", "Spotify", "YouTube", "Phone", "WhatsApp", "Camera", "Radio", "Files", "Browser", "Clock", "Weather", "Calculator", "Podcasts", "Calendar")) {
                val ri = android.content.pm.ResolveInfo()
                ri.activityInfo = android.content.pm.ActivityInfo().apply {
                    packageName = "demo." + n.lowercase(); this.name = "demo." + n.lowercase() + ".Main"
                    applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = "demo." + n.lowercase(); nonLocalizedLabel = n }
                    nonLocalizedLabel = n
                }
                ri.nonLocalizedLabel = n
                spm.addResolveInfoForIntent(li, ri)
            }
        }
        run {
            SpeedCams.load(act)
            val c = SpeedCams.all.first { it.limit == 100 }
            Gps.lat = c.lat - 0.0045; Gps.lon = c.lon; Gps.bearing = 0f; Gps.speedKmh = 92f; Gps.lastFix = SystemClock.elapsedRealtime()
            SpeedCams.alerted.clear(); Notices.clear("speedcam"); SpeedCams.tick(act); act.showHome(0); idle(); Banners.update(act); println("CAMTEST notice=${Notices.current?.title} shown=${SpeedCams.shown != null} dist=${SpeedCams.shownDist} box=${act.bannerBox?.childCount} fresh=${Gps.fresh} kmh=${Gps.speedKmh}"); act.bannerBox?.let { b -> for (i in 0 until b.childCount) { b.getChildAt(i).alpha = 1f; b.getChildAt(i).translationY = 0f } }; idle(); save(act, "$name-tesla-speedcam")
            Notices.clear("speedcam")
        }
        act.show(MainActivity.Page.APPS); save(act, "$name-tesla-apps")
        act.show(MainActivity.Page.SOURCES); save(act, "$name-tesla-settings")
        if (full) navShots("tesla")
        CarArt.Mode.force = false; act.showHome(0); save(act, "$name-tesla-parked"); CarArt.Mode.force = null
        CarArt.Mode.force = true; act.showHome(0); Thread.sleep(700); save(act, "$name-tesla-driving"); CarArt.Mode.force = null
        Prefs.carBody = "s3"; Prefs.carPhoto = false; Prefs.carPreset = ""; CarArt.reset()
        CarArt.Mode.force = false; act.showHome(0); save(act, "$name-tesla-parked-s3"); CarArt.Mode.force = null
        CarArt.Mode.force = true; act.showHome(0); Thread.sleep(700); save(act, "$name-tesla-driving-s3"); CarArt.Mode.force = null
        Prefs.plateText = "ABC 1234"; CarArt.reset()
        CarArt.Mode.force = false; act.showHome(0); save(act, "$name-tesla-parked-s3-plate"); CarArt.Mode.force = null
        Prefs.plateText = ""; CarArt.reset()
        Prefs.carBody = ""; CarArt.reset()
        Prefs.theme = "day"
        act.applyTheme()
        act.showHome(0); Gps.lastFix = SystemClock.elapsedRealtime(); save(act, "$name-tesla-day-home1")
        Prefs.theme = "night"
        Radio.resetForTest()
        println(Diag.recentLines(80).joinToString("\n"))
        ctrl.pause().stop().destroy()
    }

    @Test @Config(sdk = [34], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun ts10s_1280x720() = shoot("1280x720", true)

    @Test @Config(sdk = [34], qualifiers = "w1024dp-h600dp-land-mdpi")
    fun small_1024x600() = shoot("1024x600", false)

    @Test @Config(sdk = [34], qualifiers = "w768dp-h1024dp-port-mdpi")
    fun portrait_768x1024() = shoot("768x1024", true)
}

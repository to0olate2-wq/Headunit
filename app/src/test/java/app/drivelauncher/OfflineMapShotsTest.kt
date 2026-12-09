package app.drivelauncher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import org.junit.Assume.assumeTrue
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
 * Pictures of the navigation page on the real offline map (Dubai, from the GCC map file), day and night,
 * driving with and without a route. Runs only when CI provides the map file (env OFFLINE_MAP).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineMapShotsTest {

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun save(act: MainActivity, name: String) {
        idle()
        val v = act.window.decorView
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        val dir = File("build/screens").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Show the page, then give the offline tiles time to be drawn (they render in the background). */
    private fun settle(act: MainActivity) {
        val until = SystemClock.elapsedRealtime() + 150_000
        var quiet = 0
        while (SystemClock.elapsedRealtime() < until && quiet < 3) {
            Gps.lastFix = SystemClock.elapsedRealtime()
            act.show(MainActivity.Page.NAV); idle()
            // nothing draws by itself in the simulated device: draw once so the map asks for its tiles
            val v = act.window.decorView
            v.draw(Canvas(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)))
            Thread.sleep(1500)
            quiet = if (TileMapView.pendingTiles() == 0) quiet + 1 else 0
        }
        val m = findMap(act.window.decorView)
        println("offline shots: pending tiles ${TileMapView.pendingTiles()} drawn=${m?.lastDrawn} ${m?.lastInfo} shown=${m?.isShown} size=${m?.width}x${m?.height}")
    }

    private fun findByDesc(v: android.view.View, desc: String): android.view.View? {
        if (v.contentDescription == desc && v.isShown) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findByDesc(v.getChildAt(i), desc)?.let { return it }
        return null
    }

    private fun findMap(v: android.view.View): TileMapView? {
        if (v is TileMapView && v.isShown) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findMap(v.getChildAt(i))?.let { return it }
        return null
    }

    /** Sheikh Zayed Road near Downtown, as drawn in the map file (so the route lies on the real road). */
    private fun szr(): List<DoubleArray> {
        val z = 14
        val x = org.mapsforge.core.util.MercatorProjection.longitudeToTileX(55.2744, z.toByte())
        val y = org.mapsforge.core.util.MercatorProjection.latitudeToTileY(25.1972, z.toByte())
        val ways = (-1..1).flatMap { dx -> (-1..1).flatMap { dy -> OfflineMaps.ways(z, x + dx, y + dy) } }
        val best = ways.filter { w ->
            w.tags.any { it.key == "highway" && (it.value == "motorway" || it.value == "trunk") } &&
                w.tags.any { it.key == "name" && it.value.contains("Sheikh Zayed", true) }
        }.maxByOrNull { it.latLongs.firstOrNull()?.size ?: 0 }
        val pts = best?.latLongs?.firstOrNull()?.map { doubleArrayOf(it.latitude, it.longitude) }
        if (pts != null && pts.size >= 3) {
            // drive north-east (towards the Trade Centre)
            return if (pts.first()[0] < pts.last()[0]) pts else pts.reversed()
        }
        return listOf(doubleArrayOf(25.1850, 55.2600), doubleArrayOf(25.2100, 55.2830))
    }

    private fun shots(name: String) {
        val path = System.getenv("OFFLINE_MAP")
        assumeTrue("no offline map file", path != null && File(path).isFile)
        Motion.allowed = false
        val app = RuntimeEnvironment.getApplication()
        Prefs.init(app)
        Prefs.obdMode = "off"; Prefs.saverMin = 0; Prefs.autoUpdate = false
        Prefs.sb("setupDone", true)
        Prefs.skin = Skin.GLASS
        // the map file, as if downloaded in the app
        val dst = File(OfflineMaps.dir(app), "gcc-states.map")
        if (!dst.exists()) java.nio.file.Files.createSymbolicLink(dst.toPath(), File(path!!).absoluteFile.toPath())
        OfflineMaps.load(app)
        val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        Obd.stop()
        val road = szr()
        val start = road[road.size / 3]
        val next = road[road.size / 3 + 1]
        Gps.permission = true; Gps.accuracy = 4f; Gps.satsUsed = 9
        Gps.lat = start[0]; Gps.lon = start[1]
        Gps.bearing = Geo.bearing(start[0], start[1], next[0], next[1]).toFloat()
        Gps.speedKmh = 64f
        for (theme in listOf("day", "night")) {
            Prefs.theme = theme
            act.rebuild(); idle()
            // driving with no route
            Guide.stop()
            settle(act); save(act, "$name-offline-$theme-drive")
            // guiding along Sheikh Zayed Road
            val r = Route(road, listOf(Maneuver(road.first()[0], road.first()[1], "depart", "", 0, "Sheikh Zayed Road"),
                Maneuver(road.last()[0], road.last()[1], "turn", "right", 0, "Financial Centre Road"),
                Maneuver(road.last()[0], road.last()[1], "arrive", "", 0, "")), 3000.0, 240.0, "offline")
            var along = 0.0
            for (i in 1..road.size / 3) along += Geo.dist(road[i - 1][0], road[i - 1][1], road[i][0], road[i][1])
            Guide.setForTest(act, Dest("Dubai World Trade Centre", "Sheikh Zayed Road", road.last()[0], road.last()[1]), r, along)
            // lane arrows as they look when the offline file has lanes for the road
            Lanes.forTest = listOf(Lanes.Lane(listOf("left"), false), Lanes.Lane(listOf("through"), false),
                Lanes.Lane(listOf("through", "right"), true), Lanes.Lane(listOf("right"), true))
            settle(act); save(act, "$name-offline-$theme-guide")
            Lanes.forTest = null
            // zoom in twice while guiding: the zoom stays (no automatic zoom fighting it) and Re-center shows
            val m = findMap(act.window.decorView)!!
            val before = m.zoomTarget
            val plus = findByDesc(act.window.decorView, "Zoom in")!!
            plus.performClick(); plus.performClick(); idle()
            settle(act)
            org.junit.Assert.assertTrue("zoom kept: ${m.zoomTarget} > $before", m.zoomTarget > before + 1.0f)
            org.junit.Assert.assertTrue("Re-center shown", findByDesc(act.window.decorView, "Back to automatic zoom")?.isShown == true)
            save(act, "$name-offline-$theme-guide-zoomed")
            Guide.stop()
        }
    }

    @Test @Config(sdk = [34], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun ts10s_1280x720() = shots("1280x720")

    /** Real offline routes on the GCC map: in town and Dubai to Abu Dhabi; picture at the start. */
    @Test @Config(sdk = [34], qualifiers = "w1280dp-h720dp-land-mdpi")
    fun offlineRoutes() {
        val path = System.getenv("OFFLINE_MAP")
        assumeTrue("no offline map file", path != null && File(path).isFile)
        Motion.allowed = false
        val app = RuntimeEnvironment.getApplication()
        Prefs.init(app)
        Prefs.obdMode = "off"; Prefs.saverMin = 0; Prefs.autoUpdate = false
        Prefs.sb("setupDone", true)
        Prefs.skin = Skin.GLASS; Prefs.theme = "day"
        val dst = File(OfflineMaps.dir(app), "gcc-states.map")
        if (!dst.exists()) java.nio.file.Files.createSymbolicLink(dst.toPath(), File(path!!).absoluteFile.toPath())
        OfflineMaps.load(app)
        val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        Obd.stop()
        val trips = listOf(
            "town" to doubleArrayOf(25.1975, 55.2790, 25.0790, 55.1390),     // Dubai Mall -> Dubai Marina
            "long" to doubleArrayOf(25.1975, 55.2790, 24.4700, 54.3500))     // Dubai Mall -> Abu Dhabi
        for ((name, t) in trips) {
            val t0 = System.currentTimeMillis()
            val r = try { OfflineRoute.route(t[0], t[1], t[2], t[3]) } catch (e: Exception) { println("route $name: failed ${e.message}"); continue }
            val ms = System.currentTimeMillis() - t0
            val straight = Geo.dist(t[0], t[1], t[2], t[3])
            println("route $name: ${"%.1f".format(r.meters / 1000)} km (straight ${"%.1f".format(straight / 1000)}), " +
                "${"%.0f".format(r.seconds / 60)} min, ${r.maneuvers.size} instructions, ${r.points.size} points, $ms ms")
            r.maneuvers.take(12).forEach { println("  ${Words.instruction(it)}") }
            // car a little after the start, on the route
            val i = kotlin.math.min(8, r.points.size - 2)
            val a = r.points[i]; val b = r.points[i + 1]
            Gps.permission = true; Gps.accuracy = 4f; Gps.satsUsed = 9
            Gps.lat = a[0]; Gps.lon = a[1]; Gps.speedKmh = 50f
            Gps.bearing = Geo.bearing(a[0], a[1], b[0], b[1]).toFloat()
            var along = 0.0
            for (k in 1..i) along += Geo.dist(r.points[k - 1][0], r.points[k - 1][1], r.points[k][0], r.points[k][1])
            Guide.setForTest(act, Dest(name, "", t[2], t[3]), r, along)
            act.rebuild(); idle()
            settle(act); save(act, "1280x720-route-$name")
            Guide.stop()
        }
    }
}

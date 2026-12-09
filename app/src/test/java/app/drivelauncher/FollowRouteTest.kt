package app.drivelauncher

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

/** Guidance: the map moves the car along the route between GPS fixes (smooth, never backwards for small errors). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real Android matrices (tilt and turn)
class FollowRouteTest {
    private val wasAllowed = Motion.allowed
    @After fun tearDown() { Motion.allowed = wasAllowed }

    @Test fun pressOnTheMapGivesThePlaceUnderTheFinger() {
        Prefs.init(RuntimeEnvironment.getApplication())
        Motion.allowed = false
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        val map = TileMapView(act)
        map.measure(android.view.View.MeasureSpec.makeMeasureSpec(1000, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(600, android.view.View.MeasureSpec.EXACTLY))
        map.layout(0, 0, 1000, 600)
        map.mode = 0; map.headingUp = true; map.tilt = 45f; map.carAt = 0.75f; map.zoom = 16
        map.setPosition(25.2, 55.3, 30f)
        map.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(1000, 600, android.graphics.Bitmap.Config.ARGB_8888)))
        // the car's own spot
        val car = map.screenToLatLon(500f, 450f)!!
        assertEquals(25.2, car[0], 1e-5); assertEquals(55.3, car[1], 1e-5)
        // straight up the screen = ahead of the car, in its direction (30 degrees)
        val ahead = map.screenToLatLon(500f, 200f)!!
        val br = Geo.bearing(25.2, 55.3, ahead[0], ahead[1])
        assertEquals(30.0, br, 1.0)
        assertTrue(Geo.dist(25.2, 55.3, ahead[0], ahead[1]) > 50.0)
    }

    @Test fun carMovesAlongTheRouteBetweenFixes() {
        Prefs.init(RuntimeEnvironment.getApplication())
        Motion.allowed = true
        Prefs.sb("motion", true)
        val act = Robolectric.buildActivity(Activity::class.java).setup().get()
        val map = TileMapView(act)
        act.setContentView(map)
        shadowOf(Looper.getMainLooper()).idle()
        // a straight road north, 2 km; 1 degree of latitude ~ 111.3 km
        val pts = (0..20).map { doubleArrayOf(25.0 + it * 0.0009, 55.0) }
        val r = Route(pts, emptyList(), 2000.0, 100.0, "test")
        val t0 = SystemClock.uptimeMillis()
        map.followRoute(r.points, r.cum, 100.0, 20f, t0)
        val start = map.lat
        assertEquals(25.0 + 100.0 / 111_195.0, start, 1e-5)
        // half a second later, no new fix: moved on ~10 m (20 m/s), smoothly
        var last = start
        repeat(15) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(34))
            assertTrue("never backwards", map.lat >= last - 1e-9)
            last = map.lat
        }
        val moved = (map.lat - start) * 111_320.0
        assertTrue("moved $moved m", moved in 5.0..12.0)
        // a new fix a little behind (GPS error): the car doesn't slide back
        val before = map.lat
        map.followRoute(r.points, r.cum, 100.0 + 9.0, 20f, SystemClock.uptimeMillis())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(34))
        assertTrue("no slide back", map.lat >= before - 1e-9)
        // heading: the road goes north
        assertTrue("bearing ${map.bearing}", map.bearing < 1f || map.bearing > 359f)
    }
}

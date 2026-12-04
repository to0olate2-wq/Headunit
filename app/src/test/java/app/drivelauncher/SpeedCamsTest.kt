package app.drivelauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SpeedCamsTest {
    @Test fun aheadOnly() {
        val app = RuntimeEnvironment.getApplication()
        SpeedCams.load(app)
        assertTrue(SpeedCams.count > 1000)
        val c = SpeedCams.all.first()
        // 400 m south of the camera heading north: alert
        val r = SpeedCams.ahead(c.lat - 0.0036, c.lon, 0f)
        assertNotNull(r)
        assertTrue(r!!.second in 300..500)
        // same spot heading south: camera is behind, no alert (unless another camera is near)
        val b = SpeedCams.ahead(c.lat - 0.0036, c.lon, 180f)
        assertTrue(b == null || b.first !== c)
        // far away: none
        assertNull(SpeedCams.ahead(c.lat - 0.02, c.lon, 0f)?.takeIf { it.first === c })
        assertEquals(0.0, SpeedCams.dist(c.lat, c.lon, c.lat, c.lon), 0.001)
    }
}

package app.drivelauncher

import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Speed limits from the offline search file (tools/build-poi-index.py tables lim / lim_cell), no internet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoadLimitOfflineTest {

    private fun cell(la: Double, lo: Double) = (Math.floor(la * 100).toLong() + 9000) * 100000 + (Math.floor(lo * 100).toLong() + 18000)

    @Test fun limitFromTheOfflineFile() {
        val app = RuntimeEnvironment.getApplication()
        Prefs.init(app)
        Prefs.roadLimits = true
        PoiSearch.resetForTest(); RoadLimit.resetForTest()
        val f = PoiSearch.file(app)
        f.delete()
        SQLiteDatabase.openOrCreateDatabase(f, null).use { d ->
            d.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)")
            d.execSQL("INSERT INTO meta VALUES ('format','2')")
            d.execSQL("CREATE TABLE poi(id INTEGER PRIMARY KEY, name TEXT, kind TEXT, detail TEXT, lat REAL, lon REAL, alt TEXT)")
            d.execSQL("CREATE TABLE lim(id INTEGER PRIMARY KEY, a INT, f INT, b INT, mph INT NOT NULL, ow INT NOT NULL, name TEXT NOT NULL, pts BLOB NOT NULL)")
            d.execSQL("CREATE TABLE lim_cell(c INTEGER NOT NULL, id INTEGER NOT NULL, PRIMARY KEY(c, id)) WITHOUT ROWID")
            // a road going north-east with a 100 km/h limit
            val pts = listOf(25.1000 to 55.2000, 25.1050 to 55.2050, 25.1100 to 55.2100)
            val bb = ByteBuffer.allocate(pts.size * 8).order(ByteOrder.LITTLE_ENDIAN)
            for ((la, lo) in pts) { bb.putInt(Math.round(la * 1e6).toInt()); bb.putInt(Math.round(lo * 1e6).toInt()) }
            d.execSQL("INSERT INTO lim VALUES (1, 100, NULL, NULL, 0, 1, 'Test Road', ?)", arrayOf(bb.array()))
            for ((la, lo) in pts) d.execSQL("INSERT OR IGNORE INTO lim_cell VALUES (?, 1)", arrayOf(cell(la, lo)))
        }
        RoadLimit.appCtx = app
        // on the road, driving along it
        repeat(4) {
            RoadLimit.onFix(25.1025, 55.2025, 40f, 60f, 5f)
            Thread.sleep(300)
        }
        assertEquals(100, RoadLimit.kmh)
        assertEquals("Test Road", RoadLimit.road)
        PoiSearch.resetForTest(); RoadLimit.resetForTest()
        f.delete()
    }
}

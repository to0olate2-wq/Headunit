package app.drivelauncher

import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanesTest {

    private fun takes(l: List<Lanes.Lane>?) = l?.map { it.take }

    @Test fun parseLanes() {
        assertEquals(listOf(listOf("left"), listOf("through"), listOf("through", "right")), Lanes.parse("left|through|through;right"))
        assertEquals(listOf(listOf("left"), listOf("through"), listOf("through")), Lanes.parse("left||none"))
        assertEquals(emptyList<List<String>>(), Lanes.parse(""))
    }

    @Test fun lanesToTake() {
        val l = Lanes.parse("left|through|through;right|right")
        assertEquals(listOf(true, false, false, false), takes(Lanes.choose(l, "turn", "left")))
        assertEquals(listOf(false, false, true, true), takes(Lanes.choose(l, "turn", "right")))
        assertEquals(listOf(false, true, true, false), takes(Lanes.choose(l, "continue", "straight")))
        // a slight right with no slight_right lane: the right lanes
        assertEquals(listOf(false, false, true, true), takes(Lanes.choose(l, "turn", "slight right")))
        // U-turn from the left lane when there is no reverse arrow
        assertEquals(listOf(true, false, false, false), takes(Lanes.choose(l, "turn", "uturn")))
        // nothing to show: every lane fits, only one lane, or no lane fits
        assertNull(Lanes.choose(Lanes.parse("through|through"), "continue", "straight"))
        assertNull(Lanes.choose(Lanes.parse("left"), "turn", "left"))
        assertNull(Lanes.choose(Lanes.parse("through|through"), "turn", "left"))
        assertNull(Lanes.choose(l, "arrive", ""))
    }

    private fun cell(la: Double, lo: Double) = (Math.floor(la * 100).toLong() + 9000) * 100000 + (Math.floor(lo * 100).toLong() + 18000)

    @Test fun lanesFromTheOfflineFile() {
        val app = RuntimeEnvironment.getApplication()
        Prefs.init(app)
        PoiSearch.resetForTest()
        val f = PoiSearch.file(app)
        f.delete()
        // a one-way road going north with 3 lanes, then a right turn at its end
        val road = listOf(25.1000 to 55.2000, 25.1010 to 55.2000, 25.1020 to 55.2000)
        SQLiteDatabase.openOrCreateDatabase(f, null).use { d ->
            d.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)")
            d.execSQL("INSERT INTO meta VALUES ('format','2')")
            d.execSQL("CREATE TABLE poi(id INTEGER PRIMARY KEY, name TEXT, kind TEXT, detail TEXT, lat REAL, lon REAL, alt TEXT)")
            d.execSQL("CREATE TABLE lane(id INTEGER PRIMARY KEY, ow INT NOT NULL, fwd TEXT NOT NULL, bwd TEXT NOT NULL, pts BLOB NOT NULL)")
            d.execSQL("CREATE TABLE lane_cell(c INTEGER NOT NULL, id INTEGER NOT NULL, PRIMARY KEY(c, id)) WITHOUT ROWID")
            val bb = ByteBuffer.allocate(road.size * 8).order(ByteOrder.LITTLE_ENDIAN)
            for ((la, lo) in road) { bb.putInt(Math.round(la * 1e6).toInt()); bb.putInt(Math.round(lo * 1e6).toInt()) }
            d.execSQL("INSERT INTO lane VALUES (1, 1, 'left|through|right', '', ?)", arrayOf(bb.array()))
            for ((la, lo) in road) d.execSQL("INSERT OR IGNORE INTO lane_cell VALUES (?, 1)", arrayOf(cell(la, lo)))
        }
        val pts = road.map { doubleArrayOf(it.first, it.second) } + listOf(doubleArrayOf(25.1020, 55.2010))
        val r = Route(pts, listOf(
            Maneuver(25.1000, 55.2000, "depart", "", 0, ""),
            Maneuver(25.1020, 55.2000, "turn", "right", 0, "Side Road"),
            Maneuver(25.1020, 55.2010, "arrive", "", 0, "")), 320.0, 40.0, "offline")
        Guide.setForTest(app, Dest("x", "", 25.1020, 55.2010), r, 50.0)
        var lanes: List<Lanes.Lane>? = null
        repeat(20) { if (lanes == null) { lanes = Lanes.forNext(app); Thread.sleep(100) } }
        assertNotNull(lanes)
        assertEquals(listOf(false, false, true), takes(lanes))
        Guide.stop()
        PoiSearch.resetForTest()
        f.delete()
    }
}

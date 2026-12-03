package app.drivelauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offline POI/street search (0.6.32): query building and result ordering. No database needed here. */
class OfflinePoiTest {
    private val mall = Dest("Dubai Mall", "tourism shopping center", 25.1972, 55.2744)
    private val mallParking = Dest("Dubai Mall Cinema Parking P5", "amenity parking_entrance", 25.1968, 55.2823)
    private val szr = Dest("Sheikh Zayed Road (south)", "motorway", 25.2296, 55.2897)
    private val marinaMall = Dest("Dubai Marina Mall", "tourism shopping center", 25.0762, 55.1403)

    @Test fun tokensKeepLettersAndDigits() {
        assertEquals(listOf("dubai", "mall"), OfflinePoi.tokens("Dubai Mall"))
        assertEquals(listOf("sheikh", "zayed", "rd", "24"), OfflinePoi.tokens("Sheikh Zayed Rd. 24!"))
        assertEquals(listOf("café"), OfflinePoi.tokens("  Café  "))
        assertTrue(OfflinePoi.tokens("!!!").isEmpty())
    }

    @Test fun ftsQueryPrefixesOnlyTheLastWord() {
        assertEquals("dubai mall*", OfflinePoi.ftsQuery("Dubai Mall"))
        assertEquals("etihad*", OfflinePoi.ftsQuery("etihad"))
        assertEquals("", OfflinePoi.ftsQuery("   "))
        // quotes and punctuation can never break the MATCH expression
        assertEquals("mall of the emirates*", OfflinePoi.ftsQuery("mall \"of\" the' emirates"))
    }

    @Test fun likeFallbackMatchesEveryWord() {
        val (where, args) = OfflinePoi.likeWhere("Dubai Mall")
        assertEquals("lower(name) LIKE ? AND lower(name) LIKE ?", where)
        assertEquals(listOf("%dubai%", "%mall%"), args)
        assertEquals("" to emptyList<String>(), OfflinePoi.likeWhere("  "))
    }

    @Test fun sqliteHeaderCheck() {
        val head = ("SQLite format 3\u0000" + "....").toByteArray(Charsets.US_ASCII)
        assertTrue(OfflinePoi.looksLikeSqlite(head))
        assertFalse(OfflinePoi.looksLikeSqlite("not a database".toByteArray()))
        assertFalse(OfflinePoi.looksLikeSqlite(ByteArray(0)))
    }

    @Test fun rankHitsOrdersByRankThenDistance() {
        val hits = OfflinePoi.rankHits("dubai mall", listOf(marinaMall, mall, mallParking), 25.19, 55.27)
        // the two name-prefix hits first, nearer one first; the word-match hit last
        assertEquals(listOf("Dubai Mall", "Dubai Mall Cinema Parking P5", "Dubai Marina Mall"), hits.map { it.name })
    }

    @Test fun rankHitsListsANameOnce() {
        val near = mall
        val far = Dest("Dubai Mall", "amenity parking", 25.4, 55.5)
        val hits = OfflinePoi.rankHits("dubai mall", listOf(far, near), 25.19, 55.27)
        assertEquals(1, hits.size)
        assertEquals("tourism shopping center", hits[0].detail) // the nearer one won
    }

    @Test fun rankHitsCapsAndDropsNonMatches() {
        val many = (1..20).map { i -> Dest("Dubai Street $i", "street", 25.0 + i / 100.0, 55.0) }
        val hits = OfflinePoi.rankHits("dubai street", many + szr, Double.NaN, Double.NaN)
        assertEquals(OfflinePoi.MAX_HITS, hits.size)
        assertFalse(hits.any { it.name.startsWith("Sheikh") })
    }

    @Test fun rankHitsWithoutGpsKeepsRankOrder() {
        val hits = OfflinePoi.rankHits("sheikh zayed", listOf(szr), Double.NaN, Double.NaN)
        assertEquals(1, hits.size)
    }
}

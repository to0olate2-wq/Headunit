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

    @Test fun rankHitsListsOnePlaceOnce() {
        // the mall and its own entrance a few hundred metres away, same name: one hit, the nearer one
        val entrance = Dest("Dubai Mall", "amenity parking", 25.1995, 55.2770)
        val hits = OfflinePoi.rankHits("dubai mall", listOf(entrance, mall), 25.19, 55.27)
        assertEquals(1, hits.size)
        assertEquals("tourism shopping center", hits[0].detail)
    }

    @Test fun rankHitsKeepsEveryBranchOfAChain() {
        val far = Dest("ENOC", "amenity fuel", 25.30, 55.37)
        val near = Dest("ENOC", "amenity fuel", 25.10, 55.17)
        val mid = Dest("ENOC", "amenity fuel", 25.20, 55.27)
        val hits = OfflinePoi.rankHits("enoc", listOf(far, near, mid), 25.11, 55.18)
        assertEquals(listOf(25.10, 25.20, 25.30), hits.map { it.lat }) // all three, nearest first
    }

    @Test fun rankHitsMatchesTheArabicName() {
        val hits = OfflinePoi.rankHits("دبي مول", listOf(mall, szr), 25.19, 55.27, listOf("دبي مول", "شارع الشيخ زايد"))
        assertEquals(listOf("Dubai Mall"), hits.map { it.name })
        // an Arabic-only place (no English name) is its own name
        val shop = Dest("بقالة النور", "shop convenience", 25.2, 55.27)
        assertEquals(1, OfflinePoi.rankHits("بقالة", listOf(shop), 25.19, 55.27).size)
    }

    @Test fun spellingProofNames() {
        // same answers as norm_tokens in tools/build-poi-index.py
        assertEquals(listOf("jm", "ml"), OfflinePoi.normTokens("Al Jimi Mall"))
        assertEquals(listOf("jm", "ml"), OfflinePoi.normTokens("Al Jeemi mall"))
        assertEquals(listOf("hl"), OfflinePoi.normTokens("Hilli"))
        assertEquals(listOf("an", "ml"), OfflinePoi.normTokens("Al-Ain Mall"))
        assertEquals(listOf("an", "ml"), OfflinePoi.normTokens("Alain mall"))
        assertEquals(listOf("mhmd", "bn", "zd"), OfflinePoi.normTokens("Muhammad Bin Zaid"))
        assertEquals(listOf("shk", "klf"), OfflinePoi.normTokens("Shaikh Khalifah"))
        assertEquals(listOf("cf", "nr"), OfflinePoi.normTokens("Café Nero"))
        assertEquals(listOf("جيمي", "مول"), OfflinePoi.normTokens("الجيمي مول"))
        assertEquals(listOf("مستشفي", "عين"), OfflinePoi.normTokens("مستشفى العين"))
        assertEquals("norm : (\"jm\" \"ml\"*)", OfflinePoi.normFtsQuery("al jeemi mall"))
    }

    @Test fun rankHitsFindsOtherSpellings() {
        val jimi = Dest("Al Jimi Mall", "shop mall", 24.22, 55.72)
        val other = Dest("Bawadi Mall", "shop mall", 24.10, 55.70)
        // typed differently from the map: still found (after exact matches), the other mall not
        val hits = OfflinePoi.rankHits("jeemi mal", listOf(other, jimi), 24.2, 55.7, listOf("", ""), listOf("bwd ml", "jm ml"))
        assertEquals(listOf("Al Jimi Mall"), hits.map { it.name })
        assertTrue(OfflinePoi.normMatches("mohamed bin zayed", "mhmd bn zd str"))
        assertFalse(OfflinePoi.normMatches("jimi", "bwd ml"))
    }

    @Test fun likeFallbackAlsoChecksTheArabicName() {
        val (where, args) = OfflinePoi.likeWhere("دبي مول", withAlt = true)
        assertEquals("(lower(name) LIKE ? OR alt LIKE ?) AND (lower(name) LIKE ? OR alt LIKE ?)", where)
        assertEquals(listOf("%دبي%", "%دبي%", "%مول%", "%مول%"), args)
        assertEquals(listOf("دبي", "مول"), OfflinePoi.tokens("دبي مول"))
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

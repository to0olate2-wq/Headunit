package app.drivelauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Offline search (0.6.31): recent destinations and matching saved/recent places without internet.
 * Sample places are made up, in the Gulf where the unit drives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class OfflineSearchTest {
    private val mall = Dest("Dubai Mall", "Dubai, United Arab Emirates", 25.1972, 55.2744)
    private val home = Dest("Home", "", 24.4539, 54.3773)
    private val marina = Dest("Dubai Marina Mall", "Dubai", 25.0762, 55.1403)
    private val cafe = Dest("Café No. 1", "Corniche, Abu Dhabi", 24.4667, 54.3667)

    @Test fun recentsEmptyAndBroken() {
        assertTrue(Recents.list("").isEmpty())
        assertTrue(Recents.list("not json").isEmpty())
        assertTrue(Recents.list("""[{"name":"x"}]""").isEmpty()) // no coordinates: useless offline
        assertTrue(Recents.list("""[{"name":"","lat":"25.1","lon":"55.2"}]""").isEmpty()) // no name
    }

    @Test fun recentsAddAndOrder() {
        var j = "[]"
        j = Recents.add(j, mall, 1)
        j = Recents.add(j, home, 2)
        val l = Recents.list(j)
        assertEquals(listOf("Home", "Dubai Mall"), l.map { it.name })
        assertEquals(54.3773, l[0].lon, 1e-9)
    }

    @Test fun recentsCapped() {
        var j = "[]"
        for (i in 1..15) j = Recents.add(j, Dest("Place $i", "", 25.0 + i / 100.0, 55.0), i.toLong())
        val l = Recents.list(j)
        assertEquals(Recents.MAX, l.size)
        assertEquals("Place 15", l[0].name)
        assertEquals("Place 4", l.last().name)
    }

    @Test fun recentsSameNameMovesToFront() {
        var j = "[]"
        j = Recents.add(j, mall, 1)
        j = Recents.add(j, home, 2)
        j = Recents.add(j, Dest("Dubai Mall", "Dubai", 25.198, 55.275), 3) // same name, slightly other pin
        val l = Recents.list(j)
        assertEquals(2, l.size)
        assertEquals("Dubai Mall", l[0].name)
        assertEquals(25.198, l[0].lat, 1e-9)
    }

    @Test fun recentsNearbySpotIsTheSamePlace() {
        var j = "[]"
        j = Recents.add(j, home, 1)
        j = Recents.add(j, Dest("24.4539, 54.3774", "Coordinates", 24.45395, 54.37735), 2) // ~7 m away
        assertEquals(1, Recents.list(j).size)
    }

    @Test fun recentsFarApartBothKept() {
        var j = "[]"
        j = Recents.add(j, Dest("25.10, 55.20", "Coordinates", 25.10, 55.20), 1)
        j = Recents.add(j, Dest("25.11, 55.21", "Coordinates", 25.11, 55.21), 2)
        assertEquals(2, Recents.list(j).size)
    }

    @Test fun rankPrefixBeatsSubstring() {
        assertTrue(OfflineSearch.rank("dubai", mall.name, mall.detail) < OfflineSearch.rank("mall", mall.name, mall.detail))
        assertEquals(0, OfflineSearch.rank("dubai mall", mall.name, mall.detail))
    }

    @Test fun rankWordPrefixAndMultiWord() {
        assertEquals(1, OfflineSearch.rank("mar", marina.name, marina.detail))
        assertEquals(2, OfflineSearch.rank("mall marina", marina.name, marina.detail))
        assertEquals(-1, OfflineSearch.rank("mall sharjah", marina.name, marina.detail))
    }

    @Test fun rankDetailIsLastResort() {
        assertEquals(2, OfflineSearch.rank("no. 1", cafe.name, cafe.detail)) // every word of the query is in the name
        assertEquals(3, OfflineSearch.rank("ubai", mall.name, mall.detail)) // inside a word of the name
        assertEquals(4, OfflineSearch.rank("corniche", cafe.name, cafe.detail)) // only in the detail
        assertEquals(-1, OfflineSearch.rank("corniche", home.name, home.detail))
    }

    @Test fun searchOrdersByRankThenDistance() {
        val hits = OfflineSearch.search("dubai", emptyList(), listOf(marina, mall), 25.19, 55.27)
        assertEquals(listOf("Dubai Mall", "Dubai Marina Mall"), hits.map { it.name }) // same rank, nearer first
    }

    @Test fun searchSavedBeforeRecentDuplicate() {
        val saved = listOf(home)
        val recent = listOf(Dest("Home", "24.4539, 54.3773", 24.45391, 54.37731))
        val hits = OfflineSearch.search("home", saved, recent, Double.NaN, Double.NaN)
        assertEquals(1, hits.size)
        assertEquals("", hits[0].detail) // the saved one, not the recent copy
    }

    @Test fun searchCapsAndSkipsNonMatches() {
        val many = (1..20).map { i -> Dest("Fuel station $i", "", 25.0 + i / 1000.0, 55.0) }
        val hits = OfflineSearch.search("fuel", many, listOf(mall), Double.NaN, Double.NaN)
        assertEquals(8, hits.size)
        assertFalse(hits.any { it.name == "Dubai Mall" })
    }

    @Test fun searchEmptyQueryFindsNothing() {
        assertTrue(OfflineSearch.search("  ", listOf(home), listOf(mall), 25.0, 55.0).isEmpty())
    }

    @Test fun searchCaseAndAccents() {
        val hits = OfflineSearch.search("CAFÉ", emptyList(), listOf(cafe), Double.NaN, Double.NaN)
        assertEquals(listOf("Café No. 1"), hits.map { it.name })
    }
}

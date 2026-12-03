package app.drivelauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Places shared from the phone: Google / Apple Maps links and share text. Pure parsing plus the redirect
 * following with a fake network. The sample links are written to look like the real ones, not copied from them.
 */
class ShareLinkTest {
    private val noNet: (String) -> ShareLink.Hop = { throw IOException("offline") }
    private val noSearch: (String, Double, Double) -> List<Dest> = { _, _, _ -> throw IOException("offline") }

    private fun near(a: Double, b: Double) = assertEquals(b, a, 1e-6)

    private fun resolve(
        text: String,
        pages: Map<String, ShareLink.Hop> = emptyMap(),
        search: (String, Double, Double) -> List<Dest> = noSearch,
    ) = ShareLink.resolve(text, { pages[it] ?: throw IOException("no page for $it") }, search)

    @Test fun googlePlaceWithPin() {
        val s = ShareLink.parseUrl("https://www.google.com/maps/place/Burj+Khalifa/@25.1972,55.2744,17z/data=!3m1!4b1!4m6!3m5!1s0x3e5f:0xff45!8m2!3d25.197197!4d55.2743764!16zL20v")!!
        assertEquals("Burj Khalifa", s.name)
        near(s.lat, 25.197197); near(s.lon, 55.2743764) // the pin, not the map centre
    }

    @Test fun googlePlaceNameDecoded() {
        val s = ShareLink.parseUrl("https://www.google.com/maps/place/Caf%C3%A9+No.+1,+Abu+Dhabi/@24.45,54.37,15z")!!
        assertEquals("Café No. 1, Abu Dhabi", s.name)
        near(s.lat, 24.45); near(s.lon, 54.37)
    }

    @Test fun googleQueryForms() {
        val a = ShareLink.parseUrl("https://www.google.com/maps?q=25.2048,55.2708")!!
        near(a.lat, 25.2048); near(a.lon, 55.2708)
        val b = ShareLink.parseUrl("https://www.google.com/maps/search/?api=1&query=25.1%2C55.2")!!
        near(b.lat, 25.1); near(b.lon, 55.2)
        val c = ShareLink.parseUrl("https://www.google.com/maps/dir/?api=1&destination=24.4539,54.3773&travelmode=driving")!!
        near(c.lat, 24.4539); near(c.lon, 54.3773)
        val d = ShareLink.parseUrl("https://maps.google.com/?ll=25.3,55.4&q=25.3,55.4")!!
        near(d.lat, 25.3); near(d.lon, 55.4)
    }

    @Test fun googleNameOnly() {
        val s = ShareLink.parseUrl("https://www.google.com/maps?q=Dubai+Mall")!!
        assertEquals("Dubai Mall", s.name)
        assertFalse(s.hasPoint)
        val t = ShareLink.parseUrl("https://www.google.com/maps/search/coffee+near+me/")
        assertNull(t) // nothing a launcher can use
    }

    @Test fun googleDirectionsUseTheLastPin() {
        val s = ShareLink.parseUrl("https://www.google.com/maps/dir/Home/Mall/@25.1,55.2,12z/data=!4m2!4m1!3e0!1m0!3d25.10!4d55.20!1m0!3d25.20!4d55.30")!!
        near(s.lat, 25.20); near(s.lon, 55.30)
    }

    @Test fun googleMapViewOnly() {
        val s = ShareLink.parseUrl("https://www.google.com/maps/@25.2,55.3,15z")!!
        assertEquals("", s.name)
        near(s.lat, 25.2)
    }

    @Test fun appleLinks() {
        val a = ShareLink.parseUrl("https://maps.apple.com/?ll=25.2,55.3&q=Cafe%20Rio")!!
        assertEquals("Cafe Rio", a.name); near(a.lat, 25.2); near(a.lon, 55.3)
        val b = ShareLink.parseUrl("https://maps.apple.com/place?coordinate=25.2%2C55.3&name=Some%20Place&map=explore")!!
        assertEquals("Some Place", b.name); near(b.lon, 55.3)
        val c = ShareLink.parseUrl("https://maps.apple.com/?daddr=24.4,54.4")!!
        near(c.lat, 24.4)
        val d = ShareLink.parseUrl("https://maps.apple.com/?address=Sheikh%20Zayed%20Rd,%20Dubai")!!
        assertEquals("Sheikh Zayed Rd, Dubai", d.name); assertFalse(d.hasPoint)
    }

    @Test fun geoLinks() {
        val a = ShareLink.parseUrl("geo:25.2,55.3?q=25.2,55.3(Dubai Fountain)")!!
        assertEquals("Dubai Fountain", a.name); near(a.lat, 25.2)
        val b = ShareLink.parseUrl("geo:0,0?q=Dubai+Marina")!!
        assertEquals("Dubai Marina", b.name); assertFalse(b.hasPoint)
        val c = ShareLink.parseUrl("geo:24.5,54.4")!!
        near(c.lon, 54.4)
    }

    @Test fun badPointsAreIgnored() {
        assertNull(ShareLink.parseUrl("https://www.google.com/maps/@95.5,200.5,15z"))
        assertNull(ShareLink.parseUrl("https://www.google.com/maps/@0.0,0.0,15z"))
        assertNull(ShareLink.parseUrl("https://example.com/maps/@25.2,55.3,15z")) // not a map host
        assertNull(ShareLink.parseUrl("https://www.google.com/search?q=weather"))
    }

    @Test fun textAndLinks() {
        assertEquals("https://maps.app.goo.gl/AbC123", ShareLink.findUrl("Dubai Mall\nhttps://maps.app.goo.gl/AbC123."))
        assertEquals("Dubai Mall", ShareLink.nameBefore("Dubai Mall\nFinancial Center Rd\nhttps://maps.app.goo.gl/AbC123", "https://maps.app.goo.gl/AbC123"))
        assertEquals("", ShareLink.nameBefore("https://maps.app.goo.gl/AbC123", "https://maps.app.goo.gl/AbC123"))
        assertNull(ShareLink.findUrl("no link here"))
        assertEquals("https://x.test/a", ShareLink.textOf("android.intent.action.VIEW", "https://x.test/a", null))
        assertEquals("hi", ShareLink.textOf("android.intent.action.SEND", null, " hi "))
        assertNull(ShareLink.textOf("android.intent.action.MAIN", "https://x.test/a", "hi"))
        assertNull(ShareLink.textOf("android.intent.action.SEND", null, "  "))
    }

    @Test fun hostsAllowed() {
        for (h in listOf("maps.app.goo.gl", "goo.gl", "www.google.com", "google.ae", "maps.google.co.uk", "maps.apple.com", "consent.google.com"))
            assertTrue(h, ShareLink.allowedHost(h))
        for (h in listOf("evil.example", "google.com.evil.example", "notgoogle.com", "goo.gl.evil.test", "localhost", "192.168.1.1"))
            assertFalse(h, ShareLink.allowedHost(h))
    }

    @Test fun shortLinkFollowsRedirects() {
        val short = "https://maps.app.goo.gl/AbC123"
        val full = "https://www.google.com/maps/place/Dubai+Mall/@25.1985,55.2796,17z/data=!3m1!4b1!8m2!3d25.1984!4d55.2795"
        val r = resolve("Dubai Mall\nFinancial Center Rd\n$short", mapOf(short to ShareLink.Hop(full, null)))
        val d = r.dest!!
        assertEquals("Dubai Mall", d.name)
        near(d.lat, 25.1984); near(d.lon, 55.2795)
        assertEquals("", r.error)
    }

    @Test fun twoHopsThroughConsentPage() {
        val short = "https://goo.gl/maps/Qw9"
        val consent = ShareLink.nextLink(short, "https://consent.google.com/m?continue=https://www.google.com/maps/place/Ras+Al+Khor/@25.2,55.3,15z/data%3D!8m2!3d25.2!4d55.3&gl=DE")!!
        assertTrue(consent.startsWith("https://www.google.com/maps/place/Ras"))
        val r = resolve(short, mapOf(short to ShareLink.Hop("https://consent.google.com/m?continue=" + java.net.URLEncoder.encode("https://www.google.com/maps/place/Ras+Al+Khor/@25.2,55.3,15z/data=!8m2!3d25.2!4d55.3", "UTF-8"), null)))
        assertEquals("Ras Al Khor", r.dest!!.name)
    }

    @Test fun relativeRedirect() {
        assertEquals("https://www.google.com/maps/place/A/@1.5,2.5,3z", ShareLink.nextLink("https://maps.app.goo.gl/x", "https://www.google.com/maps/place/A/@1.5,2.5,3z"))
        assertEquals("https://goo.gl/maps/next", ShareLink.nextLink("https://goo.gl/maps/x", "/maps/next"))
        assertNull(ShareLink.nextLink("https://goo.gl/maps/x", null))
    }

    @Test fun redirectToOtherSiteIsRefused() {
        val short = "https://maps.app.goo.gl/Zzz"
        val r = resolve(short, mapOf(short to ShareLink.Hop("https://evil.example/steal?x=1", null)))
        assertNull(r.dest)
        assertTrue(r.error.contains("not a Google or Apple"))
    }

    @Test fun redirectLoopStops() {
        val a = "https://maps.app.goo.gl/A"; val b = "https://maps.app.goo.gl/B"
        val r = resolve(a, mapOf(a to ShareLink.Hop(b, null), b to ShareLink.Hop(a, null)))
        assertNull(r.dest)
        assertTrue(r.error.isNotEmpty())
    }

    @Test fun noInternetSaysSo() {
        val r = ShareLink.resolve("https://maps.app.goo.gl/AbC", noNet, noSearch)
        assertNull(r.dest)
        assertTrue(r.error.contains("no internet"))
    }

    @Test fun pageBodyFallback() {
        val short = "https://maps.app.goo.gl/Page"
        val r = resolve("Some Cafe\n$short", mapOf(short to ShareLink.Hop(null, "<html>... \"https://www.google.com/maps/preview/place/x/data=!3d25.5!4d55.5\" ...</html>")))
        assertEquals("Some Cafe", r.dest!!.name)
        near(r.dest!!.lat, 25.5)
    }

    @Test fun nameOnlyLinkUsesSearch() {
        var asked = ""
        val r = resolve("https://www.google.com/maps?q=Dubai+Mall", search = { q, _, _ -> asked = q; listOf(Dest("Dubai Mall", "Dubai, UAE", 25.198, 55.279)) })
        assertEquals("Dubai Mall", asked)
        near(r.dest!!.lat, 25.198)
    }

    @Test fun nameOnlyWithoutInternet() {
        val r = resolve("https://www.google.com/maps?q=Dubai+Mall")
        assertNull(r.dest)
        assertTrue(r.error.contains("Dubai Mall"))
    }

    @Test fun nameOnlyNoResults() {
        val r = resolve("https://www.google.com/maps?q=zzqqxx", search = { _, _, _ -> emptyList() })
        assertNull(r.dest)
        assertTrue(r.error.contains("Nothing found"))
    }

    @Test fun nothingUseful() {
        assertTrue(resolve("see you at 5").error.contains("No map link"))
        assertNull(resolve("https://www.google.com/search?q=weather").dest)
        assertNull(resolve("https://example.org/page").dest)
        assertNull(resolve("").dest)
    }

    @Test fun plainCoordinatesAndGeoText() {
        val a = resolve("25.2048, 55.2708").dest!!
        near(a.lat, 25.2048)
        val b = resolve("Meet here geo:24.5,54.4").dest!!
        near(b.lon, 54.4)
        assertNotNull(b.name)
    }

    @Test fun apple() {
        val r = resolve("https://maps.apple.com/?ll=25.2,55.3&q=Cafe%20Rio")
        assertEquals("Cafe Rio", r.dest!!.name)
    }
}

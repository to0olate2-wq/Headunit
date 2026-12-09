package app.drivelauncher

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Links that open HERE WeGo (the owner's choice of navigation app). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HereWeGoTest {
    @Test fun linksForHereWeGo() {
        Prefs.init(RuntimeEnvironment.getApplication())
        // a saved spot: drive there from where you are
        val spot = Place("Mediclinic Al Jowhara", "", 24.2501, 55.7302, "star")
        assertEquals("here.directions://v1.0/mylocation/24.2501,55.7302,Mediclinic%20Al%20Jowhara?ref=DriveLauncher&m=d", Places.hereUri(spot))
        // an address only: HERE searches it
        val addr = Place("Work", "Al Jimi Mall, Al Ain", Double.NaN, Double.NaN, "work")
        assertEquals("geo:0,0?q=Al%20Jimi%20Mall%2C%20Al%20Ain", Places.hereUri(addr))
        // "fuel near me"
        val fuel = Place("Fuel", "gas station", Double.NaN, Double.NaN, "fuel")
        assertEquals("geo:24.2,55.7?q=gas%20station", Places.hereUri(fuel, 24.2, 55.7))
        // the Maps button and split screen prefer the chosen app
        Prefs.navApp = "here"
        assertEquals("here", Prefs.navApp)
        Prefs.navApp = "builtin"
    }
}

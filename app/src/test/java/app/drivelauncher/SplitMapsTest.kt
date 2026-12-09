package app.drivelauncher

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Maps button and saved places open HERE WeGo beside the dashboard (split screen), not over the launcher. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h720dp-land-mdpi")
class SplitMapsTest {
    private fun installHere(a: MainActivity) {
        val pm = shadowOf(a.packageManager)
        val cn = ComponentName(Places.HERE, "com.here.app.maps.Main")
        pm.addActivityIfNotPresent(cn)
        pm.addIntentFilterForActivity(cn, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        pm.addIntentFilterForActivity(cn, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("here.directions")
        })
    }

    private fun start(): MainActivity {
        Motion.allowed = false
        Prefs.init(RuntimeEnvironment.getApplication())
        Prefs.obdMode = "off"
        Prefs.saverMin = 0
        Prefs.autoUpdate = false
        Prefs.sb("setupDone", true)
        Prefs.navApp = "here"
        MainActivity.pendingSplit = null
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        Obd.stop()
        while (shadowOf(a).nextStartedActivity != null) Unit // forget anything started while opening
        return a
    }

    @Test fun mapsButtonOpensHereBesideTheDashboard() {
        val a = start()
        installHere(a)
        Prefs.mapsSplit = true
        a.openNav()
        val next = shadowOf(a).nextStartedActivity
        assertEquals(DashActivity::class.java.name, next.component?.className)
        assertEquals(Places.HERE, MainActivity.pendingSplit?.`package`)
        MainActivity.pendingSplit = null
    }

    @Test fun savedPlaceRouteGoesBesideTheDashboardToo() {
        val a = start()
        installHere(a)
        Prefs.mapsSplit = true
        Places.go(a, Place("Mediclinic Al Jowhara", "", 24.2501, 55.7302, "star"))
        assertEquals(DashActivity::class.java.name, shadowOf(a).nextStartedActivity.component?.className)
        val want = MainActivity.pendingSplit
        assertNotNull(want)
        assertEquals("here.directions", want!!.data?.scheme)
        MainActivity.pendingSplit = null
    }

    @Test fun fullScreenChoiceOpensHereDirectly() {
        val a = start()
        installHere(a)
        Prefs.mapsSplit = false
        a.openNav()
        assertEquals(Places.HERE, shadowOf(a).nextStartedActivity.component?.packageName ?: "")
        assertNull(MainActivity.pendingSplit)
        Prefs.mapsSplit = true
        Prefs.navApp = "builtin"
    }
}

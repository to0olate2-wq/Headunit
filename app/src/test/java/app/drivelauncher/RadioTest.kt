package app.drivelauncher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Radio tuning-grid, MCU frequency-unit detection and preset storage. */
@RunWith(RobolectricTestRunner::class)
class RadioTest {

    @Before fun reset() {
        Prefs.init(RuntimeEnvironment.getApplication())
        Prefs.ss("radioPresets", "")
        Radio.resetForTest()
    }

    @Test fun grid() {
        assertEquals(87_500, Radio.clampToGrid(Radio.Band.FM, 80_000))
        assertEquals(108_000, Radio.clampToGrid(Radio.Band.FM, 200_000))
        assertEquals(104_400, Radio.clampToGrid(Radio.Band.FM, 104_450))
        assertEquals(104_500, Radio.nextOnGrid(Radio.Band.FM, 104_400, 1))
        assertEquals(104_300, Radio.nextOnGrid(Radio.Band.FM, 104_400, -1))
        assertEquals(87_500, Radio.nextOnGrid(Radio.Band.FM, 108_000, 1)) // wraps
        assertEquals(531, Radio.clampToGrid(Radio.Band.AM, 100))
        assertEquals(1_611, Radio.clampToGrid(Radio.Band.AM, 9_999))
        assertEquals(540, Radio.nextOnGrid(Radio.Band.AM, 531, 1))
        assertEquals(1_611, Radio.nextOnGrid(Radio.Band.AM, 531, -1)) // wraps
    }

    @Test fun freqText() {
        assertEquals("104.4", Radio.freqText(Radio.Band.FM, 104_400))
        assertEquals("87.5", Radio.freqText(Radio.Band.FM, 87_500))
        assertEquals("1404", Radio.freqText(Radio.Band.AM, 1_404))
        assertEquals("MHz", Radio.unitText(Radio.Band.FM))
        assertEquals("kHz", Radio.unitText(Radio.Band.AM))
    }

    @Test fun mcuUnits() {
        // FM in dekahertz (UNISOC units): raw 10440 = 104.4 MHz
        assertEquals(104_400, Radio.mcuToKhz(Radio.Band.FM, 10_440))
        // FM already in kHz (PX units): raw 104400 = 104.4 MHz
        Radio.resetForTest()
        assertEquals(104_400, Radio.mcuToKhz(Radio.Band.FM, 104_400))
        // AM is kHz everywhere
        Radio.resetForTest()
        assertEquals(1_404, Radio.mcuToKhz(Radio.Band.AM, 1_404))
    }

    @Test fun presets() {
        assertEquals(6, Radio.presets(Radio.Band.FM).size)
        assertNull(Radio.presets(Radio.Band.FM)[0])
        Radio.savePreset(Radio.Band.FM, 0, Radio.Preset(90_500, "Quran Kareem"))
        Radio.savePreset(Radio.Band.FM, 5, Radio.Preset(104_400, ""))
        Radio.savePreset(Radio.Band.AM, 2, Radio.Preset(1_404, "News"))
        val fm = Radio.presets(Radio.Band.FM)
        assertEquals(90_500, fm[0]?.freqKhz)
        assertEquals("Quran Kareem", fm[0]?.name)
        assertEquals(104_400, fm[5]?.freqKhz)
        assertEquals("", fm[5]?.name)
        assertNull(fm[1])
        val am = Radio.presets(Radio.Band.AM)
        assertEquals(1_404, am[2]?.freqKhz)
        assertNull(am[0])
        // overwrite and clear
        Radio.savePreset(Radio.Band.FM, 0, Radio.Preset(91_000, ""))
        assertEquals(91_000, Radio.presets(Radio.Band.FM)[0]?.freqKhz)
        Radio.savePreset(Radio.Band.FM, 0, null)
        assertNull(Radio.presets(Radio.Band.FM)[0])
        assertEquals(104_400, Radio.presets(Radio.Band.FM)[5]?.freqKhz)
    }
}

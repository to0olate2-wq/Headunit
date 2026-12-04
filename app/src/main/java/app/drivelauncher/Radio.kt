package app.drivelauncher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject

/**
 * The unit's own FM/AM tuner, driven from the launcher.
 *
 * TS10 / FYT-family head units (UIS7862 and relatives) expose every subsystem
 * through one vendor IPC service, the "main server" app `com.syu.ms`. A normal
 * app binds to it (action `com.syu.ms.toolkit`), asks for the RADIO module (1)
 * and talks raw Binder transactions: `cmd` writes, `register` subscribes to
 * updates. The wire format below matches `com.syu.ipc.IRemoteToolkit` /
 * `IRemoteModule` / `IModuleCallback` as used by the stock radio app
 * (com.syu.carradio / com.syu.radio) and documented by the FYT community.
 *
 * On units without that service the Radio screen still works as a launcher for
 * the unit's own radio app: seek buttons then send standard media keys.
 */
object Radio {
    enum class Band { FM, AM }

    /** One stored preset: frequency in kHz plus an optional station name. */
    class Preset(val freqKhz: Int, val name: String = "")

    // ---- tuner state (read on the main thread) ----
    var available = false; private set   // the vendor tuner service answered
    var powered = false; private set     // radio is the unit's audio source
    var band = Band.FM; private set
    var freqKhz = 0; private set         // last confirmed frequency (kHz), 0 = unknown
    var rdsPs = ""; private set          // station name from RDS
    var rdsRt = ""; private set          // radio text from RDS
    var stereo = false; private set
    var searching = false; private set

    private var app: Context? = null
    private var bridge: SyuBridge? = null
    private var lastBindTry = 0L
    private var fmUnitKhz = 0            // learned: 1 = MCU sends kHz, 10 = dekahertz
    private var amUnitKhz = 1
    private var stepJob: Thread? = null
    private val main = Handler(Looper.getMainLooper())

    /** Europe/GCC tuning grid: FM 87.5–108.0 in 100 kHz steps, AM 531–1611 in 9 kHz steps. */
    fun minKhz(b: Band) = if (b == Band.FM) 87_500 else 531
    fun maxKhz(b: Band) = if (b == Band.FM) 108_000 else 1_611
    fun stepKhz(b: Band) = if (b == Band.FM) 100 else 9

    fun clampToGrid(b: Band, khz: Int): Int {
        val min = minKhz(b); val max = maxKhz(b); val step = stepKhz(b)
        val c = khz.coerceIn(min, max)
        return min + (c - min) / step * step
    }

    fun nextOnGrid(b: Band, khz: Int, dir: Int): Int {
        val n = khz + dir * stepKhz(b)
        return if (n > maxKhz(b)) minKhz(b) else if (n < minKhz(b)) maxKhz(b) else n
    }

    /** "101.1" for FM, "1010" for AM. */
    fun freqText(b: Band, khz: Int): String =
        if (b == Band.FM) fmt("%.1f", khz / 1000.0) else khz.toString()

    fun unitText(b: Band) = if (b == Band.FM) "MHz" else "kHz"

    /** Convert one raw MCU frequency to kHz, learning the FM unit (kHz vs dekahertz) from its size. */
    fun mcuToKhz(b: Band, raw: Int): Int {
        if (b == Band.FM) {
            if (raw >= 20_000) { if (fmUnitKhz == 0) fmUnitKhz = 1; return raw }          // kHz
            if (raw in 6_000..12_000) { if (fmUnitKhz == 0) fmUnitKhz = 10; return raw * 10 } // dekahertz
            return if (fmUnitKhz == 1) raw else raw * 10
        }
        return raw // AM is kHz on every unit seen
    }

    // ---------------------------------------------------------------- presets

    private val presetCount = 6

    /** Stored JSON root; a blank or broken value starts over empty. */
    private fun presetsRoot(): JSONObject {
        val s = Prefs.gs("radioPresets", "{}")
        return if (s.isBlank()) JSONObject() else JSONObject(s)
    }

    /** Presets of one band, index 0..5, null = empty slot. Stored as JSON in Prefs. */
    fun presets(b: Band): Array<Preset?> {
        val arr = arrayOfNulls<Preset>(presetCount)
        try {
            val list = presetsRoot().optJSONArray(if (b == Band.FM) "fm" else "am") ?: JSONArray()
            for (i in 0 until minOf(presetCount, list.length())) {
                val o = list.optJSONObject(i) ?: continue
                arr[i] = Preset(o.optInt("f"), o.optString("n"))
            }
        } catch (_: Exception) {}
        return arr
    }

    fun savePreset(b: Band, index: Int, p: Preset?) {
        try {
            val root = presetsRoot()
            val key = if (b == Band.FM) "fm" else "am"
            val list = root.optJSONArray(key) ?: JSONArray().also { root.put(key, it) }
            while (list.length() < presetCount) list.put(JSONObject.NULL)
            if (p == null) list.put(index, JSONObject.NULL)
            else list.put(index, JSONObject().put("f", p.freqKhz).put("n", p.name))
            Prefs.ss("radioPresets", root.toString())
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- lifecycle

    /** Bind to the unit's tuner service. Retries at most every 30 s on units without it. */
    fun bind(ctx: Context) {
        if (app == null) app = ctx.applicationContext
        val b = bridge
        if (b != null && b.bound) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastBindTry < 30_000) return
        lastBindTry = now
        if (bridge == null) bridge = SyuBridge(ctx.applicationContext) { id, ints, _, strs -> main.post { onUpdate(id, ints, strs) } }
        bridge?.bind()
    }

    fun unbind() {
        stepJob?.interrupt(); stepJob = null
        bridge?.unbind()
        available = false; powered = false
        lastBindTry = 0L // the next bind() connects at once (not 30 s later)
    }

    // ---------------------------------------------------------------- commands

    /** Radio becomes the unit's audio source (wakes the tuner chip), sound unmuted. */
    fun powerOn() {
        bind(app ?: return)
        val b = bridge ?: return
        b.makeRadioActiveSource()
        b.unmute()
        powered = true
    }

    /** Sound muted and the tuner released as the unit's audio source. */
    fun powerOff() {
        stepJob?.interrupt(); stepJob = null
        val b = bridge
        if (b != null && b.bound) {
            b.mute()
            b.makeRadioInactive()
        }
        powered = false
    }

    fun setBand(b2: Band) {
        if (b2 == band) return
        band = b2; rdsPs = ""; rdsRt = ""; stereo = false
        bridge?.setBand(b2)
    }

    fun seekUp() { seek(1) }
    fun seekDown() { seek(-1) }

    private fun seek(dir: Int) {
        stepJob?.interrupt(); stepJob = null
        val b = bridge
        if (b != null && b.bound && available) {
            searching = true
            if (dir > 0) b.seekUp() else b.seekDown()
        } else {
            // fallback: most stock radio apps treat next/previous as seek
            app?.let { MediaHub.key(it, if (dir > 0) KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PREVIOUS) }
        }
    }

    fun stepUp() { step(1) }
    fun stepDown() { step(-1) }

    private fun step(dir: Int) {
        stepJob?.interrupt(); stepJob = null
        freqKhz = nextOnGrid(band, if (freqKhz > 0) freqKhz else minKhz(band), dir)
        rdsPs = ""; rdsRt = ""
        val b = bridge
        if (b != null && b.bound && available) {
            if (dir > 0) b.stepUp() else b.stepDown()
        }
    }

    /**
     * Tune to a stored preset by stepping the tuner onto its exact frequency.
     * Returns a sentence for the owner when it can't (null = tuning started or already there).
     */
    fun recallPreset(p: Preset): String? {
        stepJob?.interrupt()
        val target = clampToGrid(band, p.freqKhz)
        val b = bridge
        if (b == null || !b.bound || !available) return "Presets need the unit's tuner, which didn't answer"
        // start from the last tuner-confirmed frequency: without it the steps would land on the wrong station
        if (freqKhz <= 0) return "Tap Seek once first, then the preset"
        val start = clampToGrid(band, freqKhz)
        if (start == target) return null
        rdsPs = ""; rdsRt = ""
        stepJob = Thread {
            var cur = start
            var guard = 0
            try {
                while (cur != target && guard++ < 220 && !Thread.currentThread().isInterrupted) {
                    if (target > cur) { b.stepUp(); cur += stepKhz(band) } else { b.stepDown(); cur -= stepKhz(band) }
                    Thread.sleep(140)
                }
            } catch (_: InterruptedException) {}
        }.also { it.isDaemon = true; it.start() }
        return null
    }

    // ---------------------------------------------------------------- updates from the tuner

    private fun onUpdate(id: Int, ints: IntArray?, strs: Array<String?>?) {
        when (id) {
            U_FREQ -> {
                val raw = ints?.firstOrNull() ?: return
                val khz = mcuToKhz(band, raw)
                if (khz in minKhz(band) - stepKhz(band)..maxKhz(band) + stepKhz(band)) {
                    freqKhz = clampToGrid(band, khz)
                    searching = false
                }
            }
            U_BAND -> {
                val v = ints?.firstOrNull() ?: return
                // stock firmware reports the band as a small index; FM bands come first
                band = if (v <= 2) Band.FM else Band.AM
            }
            U_EXTRA_FREQ -> {
                // ints = [min, max, stepLen, stepCnt] in MCU units: refine the learned unit
                val max = ints?.getOrNull(1) ?: return
                if (max >= 50_000) fmUnitKhz = 1 else if (max >= 2_000) fmUnitKhz = 10 else amUnitKhz = 1
            }
            U_RDS_TEXT -> rdsRt = strs?.firstOrNull()?.trim() ?: ""
            U_RDS_PS -> rdsPs = strs?.firstOrNull()?.trim() ?: ""
            U_STEREO -> stereo = (ints?.firstOrNull() ?: 0) == 1
            U_SEARCH -> searching = (ints?.firstOrNull() ?: 0) != 0
        }
    }

    /** True once, so tests can fill the screen without a tuner. */
    fun setForTest(freq: Int, b: Band, ps: String, rt: String, on: Boolean) {
        available = true; powered = on; band = b; freqKhz = freq; rdsPs = ps; rdsRt = rt
    }

    fun resetForTest() {
        available = false; powered = false; band = Band.FM; freqKhz = 0; rdsPs = ""; rdsRt = ""; stereo = false; searching = false
        fmUnitKhz = 0
    }

    /** The unit's radio app, for the fallback "open the radio app" button. */
    fun findRadioApp(ctx: Context): String? {
        Prefs.gs("radioApp", "").takeIf { it.isNotEmpty() && Apps.canLaunch(ctx, it) }?.let { return it }
        val pm = ctx.packageManager
        val named = Apps.launchables(ctx).firstOrNull { ri ->
            val p = ri.activityInfo.packageName.lowercase()
            val l = ri.loadLabel(pm).toString().lowercase()
            ("radio" in p || "radio" in l) && "drivelauncher" !in p
        }?.activityInfo?.packageName
        return named ?: listOf("com.syu.carradio", "com.syu.radio", "com.tw.radio", "com.android.radio").firstOrNull { Apps.canLaunch(ctx, it) }
    }

    // ---- SYU wire constants ----
    const val C_SEEK_UP = 5
    const val C_SEEK_DOWN = 6
    const val C_FREQ_UP = 3
    const val C_FREQ_DOWN = 4
    const val C_BAND = 11
    const val BAND_FM = -3
    const val BAND_AM = -2
    const val C_APP_ID = 0
    const val APP_ID_RADIO = 1
    const val APP_ID_CAR_RADIO = 11
    const val APP_ID_NULL = 0
    const val C_VOL = 0
    const val VOL_MUTE = -3
    const val VOL_UNMUTE = -4

    const val U_BAND = 0
    const val U_FREQ = 1
    const val U_RDS_TEXT = 13
    const val U_RDS_PS = 14
    const val U_EXTRA_FREQ = 16
    const val U_SEARCH = 22
    const val U_STEREO = 21

    private val SUBSCRIBE = intArrayOf(U_BAND, U_FREQ, U_EXTRA_FREQ, U_STEREO, U_RDS_TEXT, U_RDS_PS, U_SEARCH)

    /** Minimal raw-Binder client for the SYU toolkit service (RADIO, MAIN and SOUND modules). */
    private class SyuBridge(
        private val ctx: Context,
        private val onUpdate: (Int, IntArray?, FloatArray?, Array<String?>?) -> Unit,
    ) {
        var bound = false; private set
        private var toolkit: IBinder? = null
        private var radio: IBinder? = null
        private var mainMod: IBinder? = null
        private var sound: IBinder? = null

        private val callback = object : Binder() {
            init { attachInterface(null, CB_DESC) }
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == TRANS_UPDATE) {
                    data.enforceInterface(CB_DESC)
                    val u = data.readInt()
                    val ints = data.createIntArray()
                    val flts = data.createFloatArray()
                    val strs = data.createStringArray()
                    try { onUpdate(u, ints, flts, strs) } catch (_: Exception) {}
                    reply?.writeNoException()
                    return true
                }
                return super.onTransact(code, data, reply, flags)
            }
        }

        private val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                toolkit = service
                radio = module(MODULE_RADIO)
                mainMod = module(MODULE_MAIN)
                sound = module(MODULE_SOUND)
                val r = radio
                if (r != null) {
                    for (u in SUBSCRIBE) transact(r, TRANS_REGISTER) { it.writeStrongBinder(callback); it.writeInt(u); it.writeInt(0) }
                    available = true
                    Diag.log("radio: tuner service connected")
                    // the user may have tapped On before the service answered
                    if (powered) { makeRadioActiveSource(); unmute() }
                } else {
                    Diag.log("radio: tuner service has no radio module")
                }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                toolkit = null; radio = null; mainMod = null; sound = null
                available = false
            }
        }

        fun bind() {
            if (bound) return
            bound = try {
                ctx.bindService(Intent("com.syu.ms.toolkit").setPackage("com.syu.ms"), conn, Context.BIND_AUTO_CREATE)
            } catch (_: Exception) { false }
            if (!bound) Diag.log("radio: no tuner service on this unit")
        }

        fun unbind() {
            if (!bound) return
            radio?.let { r -> for (u in SUBSCRIBE) transact(r, TRANS_UNREGISTER) { it.writeStrongBinder(callback); it.writeInt(u) } }
            try { ctx.unbindService(conn) } catch (_: Exception) {}
            bound = false; toolkit = null; radio = null; mainMod = null; sound = null
        }

        private fun module(code: Int): IBinder? {
            val tk = toolkit ?: return null
            val out = arrayOfNulls<IBinder>(1)
            val ok = transact(tk, TRANS_GET_MODULE, TOOLKIT_DESC, { r -> out[0] = r.readStrongBinder() }, { it.writeInt(code) })
            return if (ok) out[0] else null
        }

        private fun cmd(mod: IBinder?, command: Int, ints: IntArray? = null): Boolean {
            val m = mod ?: return false
            return transact(m, TRANS_CMD, MODULE_DESC, {}, { it.writeInt(command); it.writeIntArray(ints); it.writeFloatArray(null); it.writeStringArray(null) })
        }

        private fun transact(b: IBinder, code: Int, desc: String = MODULE_DESC, read: (Parcel) -> Unit = {}, write: (Parcel) -> Unit): Boolean {
            val data = Parcel.obtain(); val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(desc)
                write(data)
                b.transact(code, data, reply, 0)
                reply.readException()
                read(reply)
                true
            } catch (_: Throwable) { false } finally { data.recycle(); reply.recycle() }
        }

        fun seekUp() = cmd(radio, C_SEEK_UP)
        fun seekDown() = cmd(radio, C_SEEK_DOWN)
        fun stepUp() = cmd(radio, C_FREQ_UP)
        fun stepDown() = cmd(radio, C_FREQ_DOWN)
        fun setBand(b: Band) = cmd(radio, C_BAND, intArrayOf(if (b == Band.FM) BAND_FM else BAND_AM))
        fun mute() = cmd(sound, C_VOL, intArrayOf(VOL_MUTE))
        fun unmute() = cmd(sound, C_VOL, intArrayOf(VOL_UNMUTE))

        /** Both app-id variants: UNISOC builds wake the tuner on 11, older PX builds on 1. */
        fun makeRadioActiveSource() {
            if (mainMod != null) {
                cmd(mainMod, C_APP_ID, intArrayOf(APP_ID_CAR_RADIO))
                cmd(mainMod, C_APP_ID, intArrayOf(APP_ID_RADIO))
            }
        }
        fun makeRadioInactive() { cmd(mainMod, C_APP_ID, intArrayOf(APP_ID_NULL)) }

        companion object {
            const val TOOLKIT_DESC = "com.syu.ipc.IRemoteToolkit"
            const val MODULE_DESC = "com.syu.ipc.IRemoteModule"
            const val CB_DESC = "com.syu.ipc.IModuleCallback"
            const val TRANS_GET_MODULE = IBinder.FIRST_CALL_TRANSACTION + 0
            const val TRANS_CMD = IBinder.FIRST_CALL_TRANSACTION + 0
            const val TRANS_REGISTER = IBinder.FIRST_CALL_TRANSACTION + 2
            const val TRANS_UNREGISTER = IBinder.FIRST_CALL_TRANSACTION + 3
            const val TRANS_UPDATE = IBinder.FIRST_CALL_TRANSACTION + 0
            const val MODULE_MAIN = 0
            const val MODULE_RADIO = 1
            const val MODULE_SOUND = 4
        }
    }
}

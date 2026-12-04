package app.drivelauncher

import android.content.Context
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fixed speed camera alerts, offline. The camera list is bundled (assets/speedcams-ae.csv, UAE, from OpenStreetMap
 * via speedcams.world, ODbL: (c) OpenStreetMap contributors). It is volunteer data: new and mobile cameras can be missing.
 * Within [AHEAD] metres in front of the car: a banner with the distance and the limit, plus a chime.
 */
object SpeedCams {
    class Cam(val lat: Double, val lon: Double, val limit: Int)

    const val AHEAD = 600.0
    private var cams: List<Cam> = emptyList()
    private var loaded = false
    private val alerted = HashMap<Int, Long>()
    private var lastPost = 0L

    /** The camera shown by the last alert (for the screen tests). */
    @Volatile var shown: Cam? = null
        private set
    @Volatile var shownDist = 0

    val all: List<Cam> get() = cams
    val count: Int get() = cams.size

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val out = ArrayList<Cam>()
            ctx.assets.open("speedcams-ae.csv").bufferedReader().useLines { ls ->
                for (l in ls) {
                    val p = l.split(',')
                    if (p.size < 3) continue
                    out.add(Cam(p[0].toDouble(), p[1].toDouble(), p[2].toIntOrNull() ?: 0))
                }
            }
            cams = out
            Diag.log("speed cameras loaded: ${out.size}")
        } catch (e: Exception) { Diag.log("speed cameras: ${e.javaClass.simpleName} ${e.message}") }
    }

    fun dist(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val dy = (la2 - la1) * 111_320.0
        val dx = (lo2 - lo1) * 111_320.0 * cos(Math.toRadians((la1 + la2) / 2))
        return sqrt(dx * dx + dy * dy)
    }

    fun bearing(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val dy = (la2 - la1)
        val dx = (lo2 - lo1) * cos(Math.toRadians((la1 + la2) / 2))
        return (Math.toDegrees(atan2(dx, dy)) + 360) % 360
    }

    /** Nearest camera within [AHEAD] metres in front of a car at (lat, lon) heading [heading]; null when none. */
    fun ahead(lat: Double, lon: Double, heading: Float): Pair<Cam, Int>? {
        var best: Cam? = null; var bd = 1e9
        for (c in cams) {
            if (abs(c.lat - lat) > 0.0065 || abs(c.lon - lon) > 0.0075) continue
            val d = dist(lat, lon, c.lat, c.lon)
            if (d > AHEAD || d >= bd) continue
            var diff = abs(bearing(lat, lon, c.lat, c.lon) - heading) % 360
            if (diff > 180) diff = 360 - diff
            if (diff > 40) continue
            best = c; bd = d
        }
        return best?.let { it to bd.toInt() }
    }

    fun tick(ctx: Context) {
        if (!Prefs.speedCams) return
        if (!loaded) load(ctx)
        if (!Gps.fresh || Gps.lat.isNaN() || Gps.speedKmh < 25f) return
        val hit = ahead(Gps.lat, Gps.lon, Gps.bearing) ?: return
        val (c, d) = hit
        val key = (c.lat * 1e5).toInt() * 31 + (c.lon * 1e5).toInt()
        val now = SystemClock.elapsedRealtime()
        val first = (alerted[key] ?: 0L).let { it == 0L || now - it > 3 * 60_000L }
        if (first) {
            alerted[key] = now
            SpeedAlert.beep()
            Diag.log("speed camera ahead ${d} m limit ${c.limit}")
        }
        if (first || now - lastPost > 2000) {
            lastPost = now
            shown = c; shownDist = d
            val r = max(50, d / 50 * 50)
            val lim = if (c.limit > 0) "  \u00b7  limit ${if (Prefs.imperial) (c.limit * 0.621371f).toInt() else c.limit}" else ""
            val dist = if (Prefs.imperial) "${(r * 3.28084).toInt() / 50 * 50} ft" else "$r m"
            Notices.post(Notices.N("speedcam", Ic.VIDEO, "Speed camera ahead", "$dist$lim", null, now + 6000L, null))
        }
    }
}

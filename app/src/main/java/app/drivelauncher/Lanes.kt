package app.drivelauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import kotlin.math.abs
import kotlin.math.cos

/**
 * Turn lanes before a turn, like Google Maps: one arrow group per lane, the lanes to take bright.
 * Data: OpenStreetMap turn:lanes stored in the offline search file (tools/build-poi-index.py, tables lane /
 * lane_cell). Shown only where the map has lanes for the road leading to the turn.
 */
object Lanes {
    /** One lane: its arrows ("left", "through", "slight_right", ...) and whether it is one to take. */
    class Lane(val dirs: List<String>, val take: Boolean)

    /** For tests and the screen pictures: lanes to show instead of looking them up. */
    @Volatile var forTest: List<Lane>? = null

    @Volatile private var cacheKey = ""
    @Volatile private var cache: List<Lane>? = null
    @Volatile private var busy = false

    /** "left|through|through;right" -> one list of arrows per lane ("" and "none" = straight on). */
    fun parse(s: String): List<List<String>> =
        if (s.isBlank()) emptyList()
        else s.split('|').map { lane ->
            lane.split(';').map { it.trim().lowercase() }.map { if (it.isEmpty() || it == "none") "through" else it }
        }

    /** Arrow groups to look for, best first, for a turn of this kind. */
    fun wanted(type: String, modifier: String): List<Set<String>> {
        val m = modifier.lowercase()
        if (type == "arrive" || type == "depart" || type == "roundabout") return emptyList()
        return when {
            m == "uturn" || type == "uturn" -> listOf(setOf("reverse"), setOf("left"))
            m == "slight left" -> listOf(setOf("slight_left"), setOf("merge_to_left"), setOf("left"))
            m == "sharp left" -> listOf(setOf("sharp_left"), setOf("left"))
            m == "left" -> listOf(setOf("left"), setOf("slight_left", "sharp_left"))
            m == "slight right" -> listOf(setOf("slight_right"), setOf("merge_to_right"), setOf("right"))
            m == "sharp right" -> listOf(setOf("sharp_right"), setOf("right"))
            m == "right" -> listOf(setOf("right"), setOf("slight_right", "sharp_right"))
            else -> listOf(setOf("through"))
        }
    }

    /**
     * Which lanes to take for a turn. Null when the lanes don't tell (no lane has a matching arrow,
     * every lane does, or only one lane).
     */
    fun choose(lanes: List<List<String>>, type: String, modifier: String): List<Lane>? {
        if (lanes.size < 2) return null
        for (group in wanted(type, modifier)) {
            val take = lanes.map { l -> l.any { it in group } }
            if (take.none { it }) continue
            if (take.all { it }) return null
            return lanes.mapIndexed { i, l -> Lane(l, take[i]) }
        }
        return null
    }

    /**
     * Lanes for the next turn of the current route, or null. The road ~30 m before the turn is looked up in
     * the offline file (in the background; the answer is ready on the next call).
     */
    fun forNext(ctx: Context): List<Lane>? {
        forTest?.let { return it }
        val r = Guide.route ?: return null
        val m = r.maneuvers.getOrNull(Guide.next) ?: return null
        if (wanted(m.type, m.modifier).isEmpty()) return null
        val key = "${System.identityHashCode(r)}:${Guide.next}"
        if (key == cacheKey) return cache
        if (busy) return null
        busy = true
        val app = ctx.applicationContext
        Thread {
            val found = try { lookup(app, r, m) } catch (e: Exception) { Diag.log("lanes: ${e.message}"); null }
            cache = found; cacheKey = key; busy = false
        }.start()
        return null
    }

    private fun lookup(ctx: Context, r: Route, m: Maneuver): List<Lane>? {
        val d = PoiSearch.lanesDb(ctx) ?: return null
        val at = pointBefore(r, m.at, 30.0) ?: return null
        val (la, lo, br) = at
        val dLa = 0.0006; val dLo = 0.0006 / cos(Math.toRadians(la)).coerceAtLeast(0.2)
        val ids = PoiSearch.cellIds(d, "lane", doubleArrayOf(la - dLa, lo - dLo, la + dLa, lo + dLo))
        if (ids.isEmpty()) return null
        var best: String? = null; var bestD = 20.0
        for (chunk in ids.chunked(400)) {
            d.rawQuery("SELECT ow, fwd, bwd, pts FROM lane WHERE id IN (${chunk.joinToString(",")})", null).use { c ->
                while (c.moveToNext()) {
                    val (wla, wlo) = PoiSearch.points(c.getBlob(3))
                    for (i in 0 until wla.size - 1) {
                        val st = Geo.toSegment(la, lo, wla[i], wlo[i], wla[i + 1], wlo[i + 1])
                        if (st[0] >= bestD) continue
                        val segBr = Geo.bearing(wla[i], wlo[i], wla[i + 1], wlo[i + 1])
                        val diff = abs(Geo.turn(br, segBr))
                        val lanes = when {
                            diff < 50 -> c.getString(1)
                            diff > 130 && c.getInt(0) == 0 -> c.getString(2)
                            else -> null
                        }
                        if (lanes.isNullOrBlank()) continue
                        best = lanes; bestD = st[0]
                    }
                }
            }
        }
        return best?.let { choose(parse(it), m.type, m.modifier) }
    }

    /** Point and direction of the route [back] metres before [at] metres along it. */
    private fun pointBefore(r: Route, at: Double, back: Double): Triple<Double, Double, Double>? {
        val target = (at - back).coerceAtLeast(0.0)
        val p = r.points
        if (p.size < 2) return null
        var i = 0
        while (i < p.size - 2 && r.cum[i + 1] < target) i++
        val segLen = r.cum[i + 1] - r.cum[i]
        val t = if (segLen > 0) ((target - r.cum[i]) / segLen).coerceIn(0.0, 1.0) else 0.0
        val la = p[i][0] + (p[i + 1][0] - p[i][0]) * t
        val lo = p[i][1] + (p[i + 1][1] - p[i][1]) * t
        if (Geo.dist(p[i][0], p[i][1], p[i + 1][0], p[i + 1][1]) < 1.0) return null
        return Triple(la, lo, Geo.bearing(p[i][0], p[i][1], p[i + 1][0], p[i + 1][1]))
    }
}

/** The lane arrows under the next-turn panel: lanes to take white, the others faint. */
class LaneView(ctx: Context) : View(ctx) {
    var lanes: List<Lanes.Lane> = emptyList()
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun maneuver(dir: String): Maneuver = when (dir) {
        "left" -> Maneuver(0.0, 0.0, "turn", "left", 0, "")
        "slight_left", "merge_to_left" -> Maneuver(0.0, 0.0, "turn", "slight left", 0, "")
        "sharp_left" -> Maneuver(0.0, 0.0, "turn", "sharp left", 0, "")
        "right" -> Maneuver(0.0, 0.0, "turn", "right", 0, "")
        "slight_right", "merge_to_right" -> Maneuver(0.0, 0.0, "turn", "slight right", 0, "")
        "sharp_right" -> Maneuver(0.0, 0.0, "turn", "sharp right", 0, "")
        "reverse" -> Maneuver(0.0, 0.0, "turn", "uturn", 0, "")
        else -> Maneuver(0.0, 0.0, "continue", "straight", 0, "")
    }

    override fun onDraw(c: Canvas) {
        val l = lanes
        if (l.isEmpty()) return
        val h = height.toFloat()
        val cellW = minOf(width.toFloat() / l.size, h * 1.1f)
        val x0 = (width - cellW * l.size) / 2f
        val size = minOf(cellW, h) * 0.8f
        for ((i, lane) in l.withIndex()) {
            val cx = x0 + cellW * (i + 0.5f)
            val color = if (lane.take) 0xFFFFFFFF.toInt() else 0x59FFFFFF
            for (d in lane.dirs.distinct()) TurnArrow.draw(c, maneuver(d), cx, h / 2f, size, color)
            if (i > 0) {
                p.color = 0x40FFFFFF; p.strokeWidth = S.p(1.5f)
                val x = x0 + cellW * i
                var y = h * 0.18f
                while (y < h * 0.82f) { c.drawLine(x, y, x, minOf(y + S.p(4f), h * 0.82f), p); y += S.p(8f) }
            }
        }
    }
}

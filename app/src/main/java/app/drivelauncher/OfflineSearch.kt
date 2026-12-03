package app.drivelauncher

import org.json.JSONArray
import org.json.JSONObject

/**
 * Offline search (0.6.31): recent destinations, and finding saved places and recent destinations without
 * internet. The unit can be fully offline (no SIM, no hotspot), so the search box keeps working with what
 * is on it: saved places with a known spot and the places navigated to recently. Nothing here touches the
 * screen or the network; the lists are plain JSON in [Prefs.recents].
 */
object Recents {
    const val MAX = 12

    /** Newest first. Broken entries are skipped. */
    fun list(json: String): List<Dest> {
        val out = ArrayList<Dest>()
        try {
            val a = JSONArray(json)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val la = o.optString("lat").toDoubleOrNull() ?: continue
                val lo = o.optString("lon").toDoubleOrNull() ?: continue
                val name = o.optString("name")
                if (name.isNotBlank()) out.add(Dest(name, o.optString("detail"), la, lo))
            }
        } catch (_: Exception) {}
        return out
    }

    /** [d] at the front, an older copy of the same spot dropped, capped at [MAX]. [now] is kept for order checks. */
    fun add(json: String, d: Dest, now: Long): String {
        val all = listOf(d) + list(json).filter { !sameSpot(it, d) }
        val a = JSONArray()
        for (r in all.take(MAX)) a.put(
            JSONObject().put("name", r.name).put("detail", r.detail)
                .put("lat", r.lat.toString()).put("lon", r.lon.toString()).put("at", now.toString())
        )
        return a.toString()
    }

    /** Same place when the name matches or the spots are within ~120 m. */
    fun sameSpot(a: Dest, b: Dest): Boolean =
        (a.name.isNotBlank() && a.name.equals(b.name, ignoreCase = true)) ||
            Geo.dist(a.lat, a.lon, b.lat, b.lon) < 120
}

/** Match typed text against the names and details of places already on the unit. */
object OfflineSearch {
    private const val MAX_HITS = 8
    private val wordSplit = Regex("""[^\p{L}\p{N}]+""")

    /**
     * How well [q] matches: 0 = the name starts with it, 1 = a word in the name starts with it,
     * 2 = every word of [q] is in the name, 3 = the name contains it, 4 = only the detail contains it,
     * -1 = no match.
     */
    fun rank(q: String, name: String, detail: String): Int {
        val needle = q.trim().lowercase()
        if (needle.isEmpty()) return -1
        val n = name.lowercase()
        if (n.startsWith(needle)) return 0
        val words = n.split(wordSplit).filter { it.isNotEmpty() }
        if (words.any { it.startsWith(needle) }) return 1
        val qw = needle.split(wordSplit).filter { it.isNotEmpty() }
        if (qw.size > 1 && words.containsAll(qw)) return 2
        if (n.contains(needle)) return 3
        if (detail.lowercase().contains(needle)) return 4
        return -1
    }

    /**
     * Best matches first: better rank, then nearer to (lat, lon). Saved places come before recents, and a
     * place that is both is listed once.
     */
    fun search(q: String, saved: List<Dest>, recent: List<Dest>, lat: Double, lon: Double): List<Dest> {
        val seen = HashSet<String>()
        val all = (saved + recent).filter { seen.add(key(it)) }
        return all.mapNotNull { d ->
            val r = rank(q, d.name, d.detail)
            if (r < 0) null else Triple(r, if (lat.isNaN()) Double.MAX_VALUE else Geo.dist(lat, lon, d.lat, d.lon), d)
        }.sortedWith(compareBy({ it.first }, { it.second })).take(MAX_HITS).map { it.third }
    }

    /** Name plus ~11 m grid cell, so the same spot under the same name is kept once. */
    private fun key(d: Dest): String =
        d.name.lowercase() + "@" + (d.lat * 1e4).toInt() + "," + (d.lon * 1e4).toInt()
}

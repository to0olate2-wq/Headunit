package app.drivelauncher

/**
 * Offline POI and street search (0.6.32): query preparation and result ordering for the prebuilt search
 * index (tools/build-poi-index.py makes poi.db from an OSM extract). Pure Kotlin, so the tests cover it
 * without Android; the database itself is opened in [PoiSearch].
 */
object OfflinePoi {
    const val FILE_NAME = "poi.db"
    const val MAX_ROWS = 200
    const val MAX_HITS = 10

    private val word = Regex("""[\p{L}\p{N}]+""")

    /** Words of a typed query, lowercase letters and digits only. */
    fun tokens(q: String): List<String> = word.findAll(q.lowercase()).map { it.value }.toList()

    /** FTS5 MATCH expression: all words must match, the last one as a prefix ("dubai mall*"). */
    fun ftsQuery(q: String): String {
        val t = tokens(q)
        if (t.isEmpty()) return ""
        return t.dropLast(1).joinToString(" ") + (if (t.size > 1) " " else "") + t.last() + "*"
    }

    /** Fallback for old SQLite without FTS5: one LIKE condition per word. */
    fun likeWhere(q: String): Pair<String, List<String>> {
        val t = tokens(q)
        if (t.isEmpty()) return "" to emptyList()
        return t.joinToString(" AND ") { "lower(name) LIKE ?" } to t.map { "%$it%" }
    }

    /** First bytes of the file: every SQLite database starts with this string. */
    fun looksLikeSqlite(head: ByteArray): Boolean {
        val magic = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        return head.size >= magic.size && magic.indices.all { head[it] == magic[it] }
    }

    /**
     * Best matches first: better rank (same scale as [OfflineSearch.rank]), then nearer to (lat, lon).
     * The same name is listed once (the nearer or better match wins, so "Mall of the Emirates" does not
     * fill the list with its own entrances).
     */
    fun rankHits(q: String, rows: List<Dest>, lat: Double, lon: Double): List<Dest> {
        val best = LinkedHashMap<String, Triple<Int, Double, Dest>>()
        for (d in rows) {
            val r = OfflineSearch.rank(q, d.name, d.detail)
            if (r < 0) continue
            val dist = if (lat.isNaN()) Double.MAX_VALUE else Geo.dist(lat, lon, d.lat, d.lon)
            val key = d.name.lowercase()
            val cur = best[key]
            if (cur == null || r < cur.first || r == cur.first && dist < cur.second) best[key] = Triple(r, dist, d)
        }
        return best.values.sortedWith(compareBy({ it.first }, { it.second })).take(MAX_HITS).map { it.third }
    }
}

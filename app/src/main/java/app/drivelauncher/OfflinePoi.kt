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

    private val marks = Regex("""\p{Mn}+""")
    private val vowels = Regex("[aeiouy]")
    private val doubles = Regex("(.)\\1+")
    private val SIMPLE = listOf("kh" to "k", "gh" to "g", "dh" to "d", "th" to "t", "ph" to "f", "ck" to "k", "q" to "k")

    /**
     * Spelling-proof form of a name, so "Al Jeemi" finds "Al Jimi" and "Hilli" finds "Hili": no accents or
     * Arabic marks, no "al"/"el"/"the"/"ال", Latin words cut to their consonants (first letter kept,
     * kh/gh/dh/th/ph/ck/q made simple), doubled letters once. Same as norm_tokens in tools/build-poi-index.py.
     */
    fun normTokens(s: String): List<String> {
        var x = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFKD)
        x = marks.replace(x, "").replace('\u0629', '\u0647').replace('\u0649', '\u064a').replace("\u0640", "")
        val out = ArrayList<String>()
        for (m in word.findAll(x)) {
            var t = m.value
            if (t == "al" || t == "el" || t == "the" || t == "\u0627\u0644") continue
            val ascii = t.all { it.code < 128 }
            if (t.startsWith("\u0627\u0644") && t.length > 3) t = t.substring(2)
            else if ((t.startsWith("al") || t.startsWith("el")) && t.length > 4 && ascii) t = t.substring(2)
            if (ascii && t.all { it.isLetter() }) {
                if (t.length > 3 && t.last() == 'h' && t[t.length - 2] in "aeiou") t = t.dropLast(1)
                for ((a, b) in SIMPLE) t = t.replace(a, b)
                t = t.substring(0, 1) + vowels.replace(t.substring(1), "")
            }
            t = doubles.replace(t, "$1")
            if (t.isNotEmpty()) out.add(t)
        }
        return out
    }

    /** FTS5 expression on the spelling-proof column: every word, the last one as a prefix. */
    fun normFtsQuery(q: String): String {
        val t = normTokens(q)
        if (t.isEmpty()) return ""
        return "norm : (" + t.dropLast(1).joinToString(" ") { "\"$it\"" } + (if (t.size > 1) " " else "") + "\"${t.last()}\"*)"
    }

    /** Does the typed query match a name's spelling-proof words (every word, the last as a prefix)? */
    fun normMatches(q: String, norm: String): Boolean {
        val qt = normTokens(q)
        if (qt.isEmpty() || norm.isBlank()) return false
        val nt = norm.split(' ')
        return qt.withIndex().all { (i, w) -> nt.any { if (i == qt.size - 1) it.startsWith(w) else it == w || it.startsWith(w) } }
    }

    /**
     * Fallback for old SQLite without FTS5: one LIKE condition per word. With [withAlt] (index format 2)
     * each word may also match the Arabic name.
     */
    fun likeWhere(q: String, withAlt: Boolean = false): Pair<String, List<String>> {
        val t = tokens(q)
        if (t.isEmpty()) return "" to emptyList()
        if (!withAlt) return t.joinToString(" AND ") { "lower(name) LIKE ?" } to t.map { "%$it%" }
        return t.joinToString(" AND ") { "(lower(name) LIKE ? OR alt LIKE ?)" } to t.flatMap { listOf("%$it%", "%$it%") }
    }

    /** First bytes of the file: every SQLite database starts with this string. */
    fun looksLikeSqlite(head: ByteArray): Boolean {
        val magic = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        return head.size >= magic.size && magic.indices.all { head[it] == magic[it] }
    }

    /** Two places with the same name closer than this are one place (a mall and its own entrances). */
    const val SAME_PLACE_M = 1000.0

    /**
     * Best matches first: better rank (same scale as [OfflineSearch.rank]), then nearer to (lat, lon).
     * [alts] (same order as [rows], may be shorter) holds each row's Arabic name, so an Arabic query matches too.
     * The same name is listed once per place: entrances of "Mall of the Emirates" within [SAME_PLACE_M] count
     * as one, but a chain ("ENOC", "Carrefour") keeps its separate branches, nearest first.
     */
    fun rankHits(q: String, rows: List<Dest>, lat: Double, lon: Double, alts: List<String> = emptyList(),
                 norms: List<String> = emptyList()): List<Dest> {
        val scored = ArrayList<Triple<Int, Double, Dest>>()
        for ((i, d) in rows.withIndex()) {
            val r1 = OfflineSearch.rank(q, d.name, d.detail)
            val r2 = alts.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let { OfflineSearch.rank(q, it, "") } ?: -1
            var r = if (r1 < 0) r2 else if (r2 < 0) r1 else minOf(r1, r2)
            // spelled differently ("Jeemi" for "Jimi"): still a hit, after the exact ones
            if (r < 0 && normMatches(q, norms.getOrNull(i) ?: "")) r = 5
            if (r < 0) continue
            val dist = if (lat.isNaN()) Double.MAX_VALUE else Geo.dist(lat, lon, d.lat, d.lon)
            scored.add(Triple(r, dist, d))
        }
        scored.sortWith(compareBy({ it.first }, { it.second }))
        val kept = ArrayList<Dest>()
        for ((_, _, d) in scored) {
            val dup = kept.any { k -> k.name.equals(d.name, ignoreCase = true) && Geo.dist(k.lat, k.lon, d.lat, d.lon) < SAME_PLACE_M }
            if (dup) continue
            kept.add(d)
            if (kept.size == MAX_HITS) break
        }
        return kept
    }
}

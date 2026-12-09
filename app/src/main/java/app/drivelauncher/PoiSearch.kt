package app.drivelauncher

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

/**
 * Opens and queries the prebuilt offline search index (poi.db, made by tools/build-poi-index.py).
 * The file lives next to the offline maps in the app's own storage, so it also survives without any
 * import: it can be copied there by hand or with the "Import search index…" button ([MainActivity.pickPoiImport]).
 * All queries run off the main thread (callers are already on a worker thread).
 */
object PoiSearch {
    private var db: SQLiteDatabase? = null
    private var broken = false
    /** Index format 2 (tools/build-poi-index.py, Dec 2026) adds an Arabic name column `alt`. */
    private var hasAlt = false
    /** Index with spelling-proof names (column norm, Dec 2026). */
    private var hasNorm = false
    /** Nearby search box around the car: about ±55 km. */
    private const val NEAR_DEG = 0.5

    fun dir(ctx: Context): File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "search").apply { mkdirs() }
    fun file(ctx: Context): File = File(dir(ctx), OfflinePoi.FILE_NAME)
    fun has(ctx: Context): Boolean = file(ctx).isFile

    /** "273157 places, 26 MB (gcc-states-latest.osm.pbf, built 2026-12-04)" for the maps dialog. */
    fun info(ctx: Context): String {
        val f = file(ctx)
        if (!f.isFile) return ""
        val d = open(ctx) ?: return fmt("%.0f MB", f.length() / 1_048_576.0)
        return try {
            val m = d.rawQuery("SELECT key, value FROM meta", null).use { c ->
                (0 until c.count).associate { c.moveToPosition(it); c.getString(0) to c.getString(1) }
            }
            listOfNotNull(
                m["rows"]?.let { "$it places" },
                fmt("%.0f MB", f.length() / 1_048_576.0),
                m["source"]?.let { "from $it" },
            ).joinToString(", ")
        } catch (_: Exception) { fmt("%.0f MB", f.length() / 1_048_576.0) }
    }

    @Synchronized
    private fun open(ctx: Context): SQLiteDatabase? {
        if (broken) return null
        db?.let { if (it.isOpen) return it }
        val f = file(ctx)
        if (!f.isFile) return null
        return try {
            val d = SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY)
            // refuse anything that is not our index (wrong file renamed to poi.db)
            val format = d.rawQuery("SELECT value FROM meta WHERE key='format'", null).use { c ->
                if (c.moveToFirst()) c.getString(0) else ""
            }
            if (format != "1" && format != "2") throw java.io.IOException("not a search index")
            hasAlt = format == "2"
            hasNorm = try {
                d.rawQuery("SELECT value FROM meta WHERE key='norm'", null).use { it.moveToFirst() && it.getString(0) == "1" }
            } catch (_: Exception) { false }
            db = d
            d
        } catch (e: Exception) {
            Diag.log("poi index: ${e.message}")
            broken = true
            null
        }
    }

    /** Tests: forget the open file (a new one is made for each test). */
    @Synchronized
    fun resetForTest() {
        try { db?.close() } catch (_: Exception) {}
        db = null; broken = false; tables.clear()
    }

    /** The search index when it also holds speed limits (built Dec 2026 or later), else null. */
    fun limitsDb(ctx: Context): SQLiteDatabase? = withTable(ctx, "lim_cell")

    /** The search index when it also holds turn lanes (built Dec 2026 or later), else null. */
    fun lanesDb(ctx: Context): SQLiteDatabase? = withTable(ctx, "lane_cell")

    private fun withTable(ctx: Context, table: String): SQLiteDatabase? {
        val d = open(ctx) ?: return null
        val has = tables.getOrPut(table) {
            try {
                d.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { it.moveToFirst() }
            } catch (_: Exception) { false }
        }
        return if (has) d else null
    }
    private val tables = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Ids of the ways of [table] (lim, lane) in the ~1 km cells covering a box (south, west, north, east). */
    fun cellIds(d: SQLiteDatabase, table: String, b: DoubleArray): Set<Long> {
        fun cell(la: Double, lo: Double) = (kotlin.math.floor(la * 100).toLong() + 9000) * 100000 + (kotlin.math.floor(lo * 100).toLong() + 18000)
        val ids = HashSet<Long>()
        for (r in kotlin.math.floor(b[0] * 100).toLong()..kotlin.math.floor(b[2] * 100).toLong()) {
            val lo0 = cell(r / 100.0 + 0.0001, b[1]); val lo1 = cell(r / 100.0 + 0.0001, b[3])
            d.rawQuery("SELECT id FROM ${table}_cell WHERE c BETWEEN ? AND ?", arrayOf(lo0.toString(), lo1.toString())).use {
                while (it.moveToNext()) ids.add(it.getLong(0))
            }
        }
        return ids
    }

    /** Points of a way stored as little-endian int32 pairs (degrees x 1e6): latitudes, longitudes. */
    fun points(blob: ByteArray): Pair<DoubleArray, DoubleArray> {
        val bb = java.nio.ByteBuffer.wrap(blob).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val n = blob.size / 8
        val la = DoubleArray(n); val lo = DoubleArray(n)
        for (k in 0 until n) { la[k] = bb.int / 1e6; lo[k] = bb.int / 1e6 }
        return la to lo
    }

    /** Places matching [q], best first. Empty when there is no index or the query has no words. */
    fun search(ctx: Context, q: String, lat: Double, lon: Double): List<Dest> {
        val d = open(ctx) ?: return emptyList()
        if (OfflinePoi.tokens(q).isEmpty()) return emptyList()
        val rows = Rows()
        try {
            // places around the car first (a chain has hundreds of branches in the GCC), then the best matches anywhere
            if (!lat.isNaN() && !lon.isNaN()) queryFts(d, q, rows, lat, lon)
            queryFts(d, q, rows, Double.NaN, Double.NaN)
        } catch (e: Exception) {
            Diag.log("poi fts: ${e.message}")
            try {
                if (!lat.isNaN() && !lon.isNaN()) queryLike(d, q, rows, lat, lon)
                queryLike(d, q, rows, Double.NaN, Double.NaN)
            } catch (e2: Exception) { Diag.log("poi like: ${e2.message}") }
        }
        return OfflinePoi.rankHits(q, rows.dests, lat, lon, rows.alts, rows.norms)
    }

    /** Rows from one or more queries, each place once. */
    private class Rows {
        val dests = ArrayList<Dest>()
        val alts = ArrayList<String>()
        val norms = ArrayList<String>()
        private val seen = HashSet<String>()
        fun read(c: android.database.Cursor) {
            c.use {
                while (it.moveToNext()) {
                    val d = Dest(it.getString(0), it.getString(1), it.getDouble(2), it.getDouble(3))
                    if (!seen.add(d.name + "@" + d.lat + "," + d.lon)) continue
                    dests.add(d)
                    alts.add(if (it.columnCount > 4) it.getString(4).orEmpty() else "")
                    norms.add(if (it.columnCount > 5) it.getString(5).orEmpty() else "")
                }
            }
        }
    }

    /** " AND <lat/lon box>" plus its 4 arguments when (lat, lon) is known, else nothing. */
    private fun box(prefix: String, lat: Double, lon: Double): Pair<String, List<String>> =
        if (lat.isNaN() || lon.isNaN()) "" to emptyList()
        else " AND ${prefix}lat BETWEEN ? AND ? AND ${prefix}lon BETWEEN ? AND ?" to
            listOf(lat - NEAR_DEG, lat + NEAR_DEG, lon - NEAR_DEG, lon + NEAR_DEG).map { it.toString() }

    private fun queryFts(d: SQLiteDatabase, q: String, rows: Rows, lat: Double, lon: Double) {
        val m0 = OfflinePoi.ftsQuery(q)
        if (m0.isEmpty()) return
        val nq = if (hasNorm) OfflinePoi.normFtsQuery(q) else ""
        val m = if (nq.isEmpty()) m0 else "($m0) OR ($nq)"
        val (near, nearArgs) = box("p.", lat, lon)
        val alt = if (hasAlt) ", p.alt" + (if (hasNorm) ", p.norm" else "") else ""
        rows.read(d.rawQuery(
            "SELECT p.name, p.detail, p.lat, p.lon$alt FROM poi_fts f JOIN poi p ON p.id = f.rowid" +
                " WHERE poi_fts MATCH ?$near ORDER BY bm25(poi_fts) LIMIT ${OfflinePoi.MAX_ROWS}",
            (listOf(m) + nearArgs).toTypedArray()))
    }

    private fun queryLike(d: SQLiteDatabase, q: String, rows: Rows, lat: Double, lon: Double) {
        val (where, args) = OfflinePoi.likeWhere(q, hasAlt)
        if (where.isEmpty()) return
        val (near, nearArgs) = box("", lat, lon)
        val alt = if (hasAlt) ", alt" else ""
        rows.read(d.rawQuery(
            "SELECT name, detail, lat, lon$alt FROM poi WHERE $where$near LIMIT ${OfflinePoi.MAX_ROWS}",
            (args + nearArgs).toTypedArray()))
    }

    /** Copy a picked index file into place and use it. Returns a message for the toast. */
    fun import(ctx: Context, uri: Uri): String {
        val head = ByteArray(16)
        val got = (ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Couldn't open the file")).use {
            val n = it.read(head)
            if (n <= 0) throw java.io.IOException("Empty file")
            if (!OfflinePoi.looksLikeSqlite(head.copyOf(n))) throw java.io.IOException("Not a search index file (poi.db from build-poi-index.py)")
            val tmp = File(dir(ctx), "poi.db.import")
            FileOutputStream(tmp).use { out ->
                out.write(head, 0, n)
                it.copyTo(out)
            }
            tmp
        }
        synchronized(this) {
            try { db?.close() } catch (_: Exception) {}
            db = null; broken = false; tables.clear()
            val target = file(ctx)
            target.delete()
            if (!got.renameTo(target)) throw java.io.IOException("Couldn't move the file into place")
        }
        open(ctx) ?: throw java.io.IOException("The file isn't a usable search index")
        return "Search index ready: ${info(ctx)}"
    }
}

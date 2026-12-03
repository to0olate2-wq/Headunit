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
            d.rawQuery("SELECT value FROM meta WHERE key='format'", null).use { c ->
                if (!c.moveToFirst() || c.getString(0) != "1") throw java.io.IOException("not a search index")
            }
            db = d
            d
        } catch (e: Exception) {
            Diag.log("poi index: ${e.message}")
            broken = true
            null
        }
    }

    /** Places matching [q], best first. Empty when there is no index or the query has no words. */
    fun search(ctx: Context, q: String, lat: Double, lon: Double): List<Dest> {
        val d = open(ctx) ?: return emptyList()
        if (OfflinePoi.tokens(q).isEmpty()) return emptyList()
        val rows = try { queryFts(d, q) } catch (e: Exception) {
            Diag.log("poi fts: ${e.message}")
            try { queryLike(d, q) } catch (e2: Exception) { Diag.log("poi like: ${e2.message}"); emptyList() }
        }
        return OfflinePoi.rankHits(q, rows, lat, lon)
    }

    private fun read(c: android.database.Cursor): List<Dest> {
        val out = ArrayList<Dest>()
        c.use {
            while (it.moveToNext()) out.add(Dest(it.getString(0), it.getString(1), it.getDouble(2), it.getDouble(3)))
        }
        return out
    }

    private fun queryFts(d: SQLiteDatabase, q: String): List<Dest> {
        val m = OfflinePoi.ftsQuery(q)
        if (m.isEmpty()) return emptyList()
        return read(d.rawQuery(
            "SELECT p.name, p.detail, p.lat, p.lon FROM poi_fts f JOIN poi p ON p.id = f.rowid" +
                " WHERE poi_fts MATCH ? ORDER BY bm25(poi_fts) LIMIT ${OfflinePoi.MAX_ROWS}", arrayOf(m)))
    }

    private fun queryLike(d: SQLiteDatabase, q: String): List<Dest> {
        val (where, args) = OfflinePoi.likeWhere(q)
        if (where.isEmpty()) return emptyList()
        return read(d.rawQuery(
            "SELECT name, detail, lat, lon FROM poi WHERE $where LIMIT ${OfflinePoi.MAX_ROWS}", args.toTypedArray()))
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
            db = null; broken = false
            val target = file(ctx)
            target.delete()
            if (!got.renameTo(target)) throw java.io.IOException("Couldn't move the file into place")
        }
        open(ctx) ?: throw java.io.IOException("The file isn't a usable search index")
        return "Search index ready: ${info(ctx)}"
    }
}

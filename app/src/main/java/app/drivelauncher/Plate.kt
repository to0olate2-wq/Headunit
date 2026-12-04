package app.drivelauncher

import android.content.Context
import android.graphics.*
import org.json.JSONObject

/**
 * The owner's number plate text, written onto the blank plate of the rendered Sonata pictures.
 * The pictures carry a blank plate; plates.json says where its 4 corners are in each picture.
 */
object Plate {
    private var quads: JSONObject? = null
    private var cachedText = ""
    private var cachedBmp: Bitmap? = null
    private val m = Matrix()
    private val bp = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    fun clean(s: String) = s.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' || it == ' ' || it == '-' }.trim().take(8)

    private fun load(ctx: Context): JSONObject? {
        quads?.let { return it }
        quads = try { ctx.assets.open("car/s3/plates.json").use { JSONObject(String(it.readBytes())) } } catch (_: Exception) { null }
        return quads
    }

    private fun bitmap(text: String): Bitmap {
        if (text == cachedText && cachedBmp != null) return cachedBmp!!
        val w = 400; val h = 100
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFFF2F3F1.toInt(); c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = 0xFF4A4D52.toInt(); c.drawRect(5f, 5f, w - 5f, h - 5f, p)
        p.style = Paint.Style.FILL; p.color = 0xFF16181B.toInt(); p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER
        p.textSize = 70f
        val tw = p.measureText(text)
        if (tw > w - 40f) p.textSize = 70f * (w - 40f) / tw
        c.drawText(text, w / 2f, h / 2f - (p.ascent() + p.descent()) / 2f, p)
        cachedText = text; cachedBmp = b
        return b
    }

    /**
     * Draw the plate text over a picture drawn into [dst]. [which] is "parked" or "rear".
     * Only when the owner typed a text and the picture is the Sonata set.
     */
    fun draw(ctx: Context, c: Canvas, which: String, dst: RectF, picW: Int, picH: Int) {
        if (Prefs.carBody != "s3" && which == "parked") return
        val text = clean(Prefs.plateText)
        if (text.isEmpty()) return
        val q = load(ctx)?.optJSONObject(which) ?: return
        val arr = q.optJSONArray("quad") ?: return
        val sw = q.optInt("w", picW).toFloat()
        val sh = sw * picH / picW
        val pts = FloatArray(8)
        for (i in 0 until 4) {
            pts[i * 2] = dst.left + (arr.getJSONArray(i).getDouble(0).toFloat() / sw) * dst.width()
            pts[i * 2 + 1] = dst.top + (arr.getJSONArray(i).getDouble(1).toFloat() / sh) * dst.height()
        }
        val b = bitmap(text)
        val src = floatArrayOf(0f, 0f, b.width.toFloat(), 0f, b.width.toFloat(), b.height.toFloat(), 0f, b.height.toFloat())
        if (!m.setPolyToPoly(src, 0, pts, 0, 4)) return
        c.save(); c.concat(m); c.drawBitmap(b, 0f, 0f, bp); c.restore()
    }
}

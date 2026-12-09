package app.drivelauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.LruCache
import android.view.View
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Lightweight dark street map from raster tiles, cached on disk so it keeps
 * working offline in areas you've driven before. Follows the car.
 * Sources (no API key needed), tried in order: Esri World Dark Gray, then
 * OpenStreetMap with a dark colour filter if the first one stops answering.
 */
class TileMapView(ctx: Context) : View(ctx) {
    var lat = Double.NaN
    var lon = Double.NaN
    var bearing = 0f
    /** Whole zoom level (buttons, saved zoom). Setting it moves [zoomTarget]. */
    var zoom: Int
        get() = Math.round(zoomTarget)
        set(v) { zoomTarget = v.toFloat() }
    /** The zoom wanted, also between levels (guidance zooms like Google Maps); the map glides to it. */
    var zoomTarget = 16f
        set(v) { field = v.coerceIn(3f, 19f); invalidate() }
    private var zoomNow = Float.NaN
    private var zoomAt = 0L
    /** 0 follow the car, 1 fit [route], 2 centre on [fixed] */
    var mode = 0
        set(v) { field = v; invalidate() }
    var route: List<DoubleArray>? = null
        set(v) { field = v; invalidate() }
    var fixed: DoubleArray? = null
        set(v) { field = v; invalidate() }
    var showParking = true
    /** Turn the map so the road ahead points up (navigation). */
    var headingUp = false
    /** Tilt of the map plane in degrees (0 = flat, at most 60). Only used while the map turns with the car. */
    var tilt = 0f
    /** Car picture drawn instead of the arrow while the map turns with the car (null = arrow). */
    var marker: android.graphics.Bitmap? = null
    /** Google Maps look for guidance: blue route with a dark edge and a blue arrow. */
    var googleStyle = false
    /** Route drawn only from this point on (the road already driven is left out), starting at [routeHead]. */
    var routeFrom = 0
    var routeHead: DoubleArray? = null
    private val tiltM = android.graphics.Matrix()
    /** Where the car sits, as a share of the height (follow mode). */
    var carAt = 0.62f
    /** Point to mark (next turn), or null. */
    var mark: DoubleArray? = null
    /** Drag with a finger to look around (then it stays there until [mode] is set back to 0). */
    var pannable = false
    /** Called when the owner drags the map. */
    var onPanned: (() -> Unit)? = null
    /** For checking: tiles drawn in the last frame and how the view was set up. */
    var lastDrawn = 0
    var lastInfo = ""
    private var lastCLat = Double.NaN
    private var lastCLon = Double.NaN
    private var lastWorld = 0.0
    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    /** Two-finger pinch zooms (also while guiding, when the map can't be dragged). Off by default. */
    var pinchZoom = false
    /** Called when the person zooms with two fingers. */
    var onUserZoom: (() -> Unit)? = null
    private var scaling = false
    private val scaler = android.view.ScaleGestureDetector(ctx, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: android.view.ScaleGestureDetector): Boolean { scaling = true; return true }
        override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
            val dz = (kotlin.math.ln(d.scaleFactor.toDouble()) / kotlin.math.ln(2.0)).toFloat()
            if (dz.isFinite() && dz != 0f) {
                zoomTarget += dz
                zoomNow = zoomTarget // follow the fingers at once, no glide
                onUserZoom?.invoke()
            }
            return true
        }
    })

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (pinchZoom) scaler.onTouchEvent(e)
        if (!pannable) {
            if (!pinchZoom) return super.onTouchEvent(e)
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { scaling = false; parent?.requestDisallowInterceptTouchEvent(true) }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (!scaling) performClick()
                    scaling = false
                }
            }
            return true
        }
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; dragging = false; scaling = false; longFired = false
                pressX = e.x; pressY = e.y
                parent?.requestDisallowInterceptTouchEvent(true)
                if (onLongPress != null) postDelayed(longPress, 600)
            }
            android.view.MotionEvent.ACTION_POINTER_DOWN, android.view.MotionEvent.ACTION_POINTER_UP -> {
                removeCallbacks(longPress)
                // a finger came or went: carry on dragging from where the fingers are now (no jump)
                val keep = if (e.actionMasked == android.view.MotionEvent.ACTION_POINTER_UP && e.actionIndex == 0) 1 else 0
                if (keep < e.pointerCount) { downX = e.getX(keep); downY = e.getY(keep) }
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (scaling || e.pointerCount > 1) return true
                val dx = e.x - downX; val dy = e.y - downY
                if (!dragging && kotlin.math.hypot(dx, dy) > S.p(12f)) { dragging = true; removeCallbacks(longPress) }
                if (dragging && !lastCLat.isNaN() && lastWorld > 0) {
                    val nx = ux(lastCLon) - dx / lastWorld
                    val ny = (uy(lastCLat) - dy / lastWorld).coerceIn(0.0, 1.0)
                    val la = Math.toDegrees(Math.atan(Math.sinh(PI * (1 - 2 * ny))))
                    val lo = ((nx * 360.0 - 180.0 + 540.0) % 360.0) - 180.0
                    fixed = doubleArrayOf(la, lo); mode = 2
                    downX = e.x; downY = e.y
                    onPanned?.invoke()
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!dragging && !scaling && !longFired) performClick()
                scaling = false
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    /** Press and hold on the map (not while dragging): the spot under the finger. */
    var onLongPress: ((Double, Double) -> Unit)? = null
    private var longFired = false
    private var pressX = 0f
    private var pressY = 0f
    private val longPress = Runnable {
        if (dragging || scaling) return@Runnable
        val ll = screenToLatLon(pressX, pressY) ?: return@Runnable
        longFired = true
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        onLongPress?.invoke(ll[0], ll[1])
    }

    // how the last frame was drawn, to turn a screen point back into a place
    private val viewM = android.graphics.Matrix()
    private val viewInv = android.graphics.Matrix()
    private var viewOk = false
    private var lastX0 = 0.0
    private var lastY0 = 0.0

    /** The place (lat, lon) shown at a point of the view, as last drawn (turned and tilted views too). */
    fun screenToLatLon(x: Float, y: Float): DoubleArray? {
        if (!viewOk || lastWorld <= 0) return null
        val pt = floatArrayOf(x, y)
        viewInv.mapPoints(pt)
        val nx = (pt[0] + lastX0) / lastWorld
        val ny = ((pt[1] + lastY0) / lastWorld).coerceIn(0.0, 1.0)
        val la = Math.toDegrees(Math.atan(Math.sinh(PI * (1 - 2 * ny))))
        val lo = ((nx * 360.0 - 180.0 + 540.0) % 360.0) - 180.0
        return doubleArrayOf(la, lo)
    }

    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rf = RectF()
    private val cacheDir = File(ctx.cacheDir, "tiles2")

    // ---- smooth movement: the car glides between 1 Hz GPS fixes instead of jumping
    private var tLat = Double.NaN
    private var tLon = 0.0
    private var tBr = 0f
    private var tSpeed = 0f      // m/s at the last fix
    private var tAt = 0L
    private var frameAt = 0L
    private var looping = false
    // ---- following a route (guidance): the car moves along the route line every frame
    private var fPts: List<DoubleArray>? = null
    private var fCum: DoubleArray? = null
    private var fDone = 0.0          // metres along the route at the last fix
    private var fSpeed = 0f          // m/s at the last fix
    private var fFixAt = 0L          // uptime of the last fix
    private var shownDone = Double.NaN

    /**
     * Guidance: put the car [done] metres along the route (fix at [fixAt]) and keep moving it along the
     * route at [speedMps] between fixes, with the road ahead up. Smooth at any speed: no jumps from fix to
     * fix, no cutting corners, and it never slides backwards for small GPS errors.
     */
    fun followRoute(pts: List<DoubleArray>, cum: DoubleArray, done: Double, speedMps: Float, fixAt: Long) {
        if (pts.size < 2 || cum.size != pts.size) return
        if (pts !== fPts) { fPts = pts; fCum = cum; shownDone = Double.NaN }
        if (fixAt == fFixAt && !shownDone.isNaN()) { kick(); return }
        fDone = done; fSpeed = if (speedMps in 0.5f..70f) speedMps else 0f; fFixAt = fixAt
        val now = SystemClock.uptimeMillis()
        tAt = now
        if (!Motion.on || !isShown || shownDone.isNaN() || kotlin.math.abs(done - shownDone) > 250.0) {
            shownDone = done
            placeOnRoute(shownDone, snapBearing = true)
            invalidate()
        }
        frameAt = now
        kick()
    }

    fun stopFollow() { fPts = null; fCum = null; shownDone = Double.NaN }

    /** Point [d] metres along the followed route. */
    private fun along(d: Double, out: DoubleArray) {
        val p = fPts ?: return; val cum = fCum ?: return
        val x = d.coerceIn(0.0, cum.last())
        var lo = 0; var hi = cum.size - 1
        while (hi - lo > 1) { val m = (lo + hi) ushr 1; if (cum[m] <= x) lo = m else hi = m }
        val seg = cum[hi] - cum[lo]
        val t = if (seg > 0) (x - cum[lo]) / seg else 0.0
        out[0] = p[lo][0] + (p[hi][0] - p[lo][0]) * t
        out[1] = p[lo][1] + (p[hi][1] - p[lo][1]) * t
    }
    private val aP = DoubleArray(2); private val bP = DoubleArray(2)

    /** Car at [d] metres along; the view turns towards the road 5 m behind to 35 m ahead (smooth through bends). */
    private fun placeOnRoute(d: Double, snapBearing: Boolean, dt: Float = 0f) {
        along(d, aP); lat = aP[0]; lon = aP[1]
        along(d - 5.0, aP); along(d + 35.0, bP)
        val dy = bP[0] - aP[0]; val dx = (bP[1] - aP[1]) * cos(Math.toRadians(aP[0]))
        if (kotlin.math.abs(dx) + kotlin.math.abs(dy) < 1e-9) return
        val want = ((Math.toDegrees(kotlin.math.atan2(dx, dy)) + 360.0) % 360.0).toFloat()
        if (snapBearing) { bearing = want; return }
        var diff = ((want - bearing + 540f) % 360f) - 180f
        val kb = 1f - kotlin.math.exp(-dt / 0.45f)
        diff = (diff * kb).coerceIn(-90f * dt, 90f * dt)
        bearing = (bearing + diff + 360f) % 360f
    }

    private var lastFrameAt = 0L

    private val frame = object : Runnable {
        override fun run() {
            looping = false
            if (!isAttachedToWindow || !isShown) return
            if (fPts == null && tLat.isNaN()) return
            if (fPts != null && shownDone.isNaN()) return
            val now = SystemClock.uptimeMillis()
            // ~30 frames a second, in step with the screen refresh (no judder)
            if (now - lastFrameAt < 28) { looping = true; postOnAnimationDelayed(this, (28 - (now - lastFrameAt)).coerceAtLeast(1)); return }
            lastFrameAt = now
            val dt = ((now - frameAt) / 1000f).coerceIn(0.001f, 0.1f)
            frameAt = now
            if (fPts != null && !shownDone.isNaN()) {
                // where the car should be now: the fix moved on at its speed (at most 3 s ahead)
                val age = ((now - fFixAt) / 1000.0).coerceIn(0.0, 3.0)
                val target = fDone + fSpeed * age
                val next = shownDone + fSpeed * dt
                var d = next + (target - next) * (1.0 - kotlin.math.exp(-dt / 0.9))
                if (d < shownDone && shownDone - d < 40.0) d = shownDone // never slide back for small errors
                shownDone = d
                placeOnRoute(shownDone, snapBearing = false, dt = dt)
                invalidate()
                val still = fSpeed < 0.5f && kotlin.math.abs(target - shownDone) < 0.3
                if (!still || age < 1.0) kick()
                return
            }
            val age = ((now - tAt) / 1000f).coerceIn(0f, 1.2f)
            val m = (tSpeed * age).toDouble()
            val rad = Math.toRadians(tBr.toDouble())
            val goalLa = tLat + m * cos(rad) / 111320.0
            val goalLo = tLon + m * kotlin.math.sin(rad) / (111320.0 * cos(Math.toRadians(tLat)).coerceAtLeast(0.01))
            val k = 1.0 - kotlin.math.exp(-dt / 0.30)
            lat += (goalLa - lat) * k
            lon += (goalLo - lon) * k
            var d = ((tBr - bearing + 540f) % 360f) - 180f
            val kb = 1f - kotlin.math.exp(-dt / 0.35f)
            d = (d * kb).coerceIn(-120f * dt, 120f * dt)
            bearing = (bearing + d + 360f) % 360f
            invalidate()
            val settled = abs(goalLa - lat) < 1e-7 && abs(goalLo - lon) < 1e-7 && abs(((tBr - bearing + 540f) % 360f) - 180f) < 0.3f
            if (!(settled && age >= 1.2f) && !(tSpeed < 0.5f && settled)) kick()
        }
    }
    private fun kick() {
        if (looping) return
        looping = true
        // always a little in the future (an immediate re-post could spin without time moving on)
        postOnAnimationDelayed(frame, 1)
    }
    private fun abs(x: Double) = if (x < 0) -x else x
    private fun abs(x: Float) = if (x < 0) -x else x

    fun setPosition(la: Double, lo: Double, br: Float, speedMps: Float = Gps.speedKmh / 3.6f) {
        if (fPts != null) stopFollow()
        val now = SystemClock.uptimeMillis()
        val jump = if (lat.isNaN() || la.isNaN()) 1e9 else {
            val dy = (la - lat) * 111320.0
            val dx = (lo - lon) * 111320.0 * cos(Math.toRadians(la))
            kotlin.math.sqrt(dx * dx + dy * dy)
        }
        val snap = !Motion.on || mode == 2 || lat.isNaN() || jump > 150.0 || now - tAt > 5000L || !isShown
        tLat = la; tLon = lo; tBr = br; tSpeed = if (speedMps in 0.5f..70f) speedMps else 0f; tAt = now
        if (snap) {
            if (la != lat || lo != lon || br != bearing) { lat = la; lon = lo; bearing = br; invalidate() }
            return
        }
        frameAt = now
        kick()
    }

    override fun onDetachedFromWindow() { removeCallbacks(frame); looping = false; super.onDetachedFromWindow() }

    private fun ux(lon: Double) = (lon + 180.0) / 360.0
    private fun uy(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        path.reset(); rf.set(0f, 0f, w, h)
        path.addRoundRect(rf, S.p(Skin.radius - 1f), S.p(Skin.radius - 1f), Path.Direction.CW)
        c.clipPath(path)
        p.style = Paint.Style.FILL
        p.color = C.MAP_BG
        c.drawRect(0f, 0f, w, h, p)
        // the downloaded offline map when it covers where we look, else the online maps
        val lookLa = if (mode == 2 && fixed != null) fixed!![0] else lat
        val lookLo = if (mode == 2 && fixed != null) fixed!![1] else lon
        val offline = !lookLa.isNaN() && OfflineMaps.covers(lookLa, lookLo)
        val src = if (offline) (if (C.night) OFF_NIGHT else OFF_DAY) else (if (C.night) NIGHT else DAY)[srcIdx]
        tilePaint.colorFilter = if (src.dark) DARK else null
        // zoom glides (about half a second) instead of jumping a whole level, like Google Maps
        val nowMs = SystemClock.uptimeMillis()
        if (zoomNow.isNaN() || !Motion.on || mode == 1) zoomNow = zoomTarget
        else {
            val dt = ((nowMs - zoomAt) / 1000f).coerceIn(0f, 0.1f)
            zoomNow += (zoomTarget - zoomNow) * (1f - kotlin.math.exp(-dt / 0.5f))
            if (abs(zoomTarget - zoomNow) < 0.004f) zoomNow = zoomTarget
        }
        zoomAt = nowMs
        if (zoomNow != zoomTarget) postInvalidateOnAnimation()
        val zLevel = Math.round(zoomNow)
        val zScale = if (mode == 1) 1f else Math.pow(2.0, (zoomNow - zLevel).toDouble()).toFloat()
        // offline map: drawn bigger (roads, names) so it reads from the driver's seat like Google Maps does
        val base = 256f * max(1f, S.u) * (if (offline) OFF_MAG else 1f) * zScale

        // what to centre on, and at which zoom
        var cLat = lat; var cLon = lon; var z0 = zLevel
        val r = route
        var ax = w / 2f; var ay = h * carAt
        when {
            mode == 1 && r != null && r.size >= 2 -> {
                val x0 = r.minOf { ux(it[1]) }; val x1 = r.maxOf { ux(it[1]) }
                val y0 = r.minOf { uy(it[0]) }; val y1 = r.maxOf { uy(it[0]) }
                val spanX = max(x1 - x0, 1e-7); val spanY = max(y1 - y0, 1e-7)
                val zf = min(ln(w * 0.8 / (spanX * base)) / ln(2.0), ln(h * 0.8 / (spanY * base)) / ln(2.0))
                z0 = floor(zf).toInt().coerceIn(3, 17)
                cLon = (x0 + x1) / 2 * 360.0 - 180.0
                val my = (y0 + y1) / 2
                cLat = Math.toDegrees(Math.atan(Math.sinh(PI * (1 - 2 * my))))
                ax = w / 2f; ay = h / 2f
            }
            mode == 2 && fixed != null -> {
                cLat = fixed!![0]; cLon = fixed!![1]; ax = w / 2f; ay = h / 2f
            }
        }
        if (cLat.isNaN() || cLon.isNaN()) {
            text(c, "Waiting for GPS position…", w / 2, h / 2)
            return
        }
        val z = min(z0, src.maxZ)
        val ts = base * (1 shl (z0 - z))
        val n = 1 shl z
        val world = n * ts.toDouble()
        val x0 = ux(cLon) * world - ax
        val y0 = uy(cLat) * world - ay
        lastCLat = cLat; lastCLon = cLon; lastWorld = world
        val rotate = headingUp && mode == 0
        // Camera: the map turns around the car (rotate) and, while guiding, the ground plane leans back with a
        // real perspective (near road big, far road small, the screen always fully covered).
        // Ground point (dx, dy) relative to the car -> screen: (dx / W, cos(t) * dy / W), W = 1 - k * dy.
        val tiltDeg = if (rotate) tilt.coerceIn(0f, 60f) else 0f
        val tilted = tiltDeg > 0.5f
        val cosT = kotlin.math.cos(Math.toRadians(tiltDeg.toDouble())).toFloat()
        val persp = if (tilted) kotlin.math.sin(Math.toRadians(tiltDeg.toDouble())).toFloat() / (1.6f * h) else 0f
        fun wAt(dy: Float) = 1f - persp * dy
        // the ground seen through the screen edges (top edge is the farthest road)
        val dyTop = (-ay / (cosT - ay * persp)).coerceAtLeast(-6f * h)
        val dyBot = (h - ay) / (cosT + (h - ay) * persp)
        val tx0: Int; val tx1: Int; val ty0: Int; val ty1: Int
        val bRad = Math.toRadians(bearing.toDouble())
        val cosB = kotlin.math.cos(bRad); val sinB = kotlin.math.sin(bRad)
        if (rotate) {
            var mnX = Double.MAX_VALUE; var mxX = -Double.MAX_VALUE; var mnY = Double.MAX_VALUE; var mxY = -Double.MAX_VALUE
            for (dy in floatArrayOf(dyTop, dyBot)) for (u in floatArrayOf(-ax, w - ax)) {
                val gx = (u * wAt(dy)).toDouble(); val gy = dy.toDouble()
                // back from the turned screen to the north-up map
                val mx = gx * cosB - gy * sinB; val my = gx * sinB + gy * cosB
                mnX = min(mnX, mx); mxX = max(mxX, mx); mnY = min(mnY, my); mxY = max(mxY, my)
            }
            tx0 = floor((x0 + ax + mnX) / ts).toInt(); tx1 = floor((x0 + ax + mxX) / ts).toInt()
            ty0 = floor((y0 + ay + mnY) / ts).toInt(); ty1 = floor((y0 + ay + mxY) / ts).toInt()
        } else {
            tx0 = floor(x0 / ts).toInt(); tx1 = floor((x0 + w) / ts).toInt()
            ty0 = floor(y0 / ts).toInt(); ty1 = floor((y0 + h) / ts).toInt()
        }
        c.save()
        if (tilted) {
            tiltM.setValues(floatArrayOf(1f, 0f, 0f, 0f, cosT, 0f, 0f, -persp, 1f))
            tiltM.preTranslate(-ax, -ay)
            tiltM.postTranslate(ax, ay)
            c.concat(tiltM)
        }
        if (rotate) c.rotate(-bearing, ax, ay)
        // remember this frame's view, for screenToLatLon
        if (tilted) viewM.set(tiltM) else viewM.reset()
        if (rotate) viewM.preRotate(-bearing, ax, ay)
        viewOk = viewM.invert(viewInv)
        lastX0 = x0; lastY0 = y0
        /** Is a tile (centre cx, cy in world pixels, size sz) on screen? Returns its size on screen (0 = off). */
        fun onScreen(cx: Double, cy: Double, sz: Float): Float {
            if (!rotate) return 1f
            val mx = cx - x0 - ax; val my = cy - y0 - ay
            val gx = (mx * cosB + my * sinB).toFloat(); val gy = (-mx * sinB + my * cosB).toFloat()
            val r = sz * 0.75f
            if (gy < dyTop - r || gy > dyBot + r) return 0f
            val wd = wAt(gy.coerceIn(dyTop, dyBot))
            if (gx < -ax * wd - r * 1.5f || gx > (w - ax) * wd + r * 1.5f) return 0f
            return 1f / wd
        }
        var drawn = 0
        fun drawTiles(zz: Int, size: Float, a0: Int, a1: Int, b0: Int, b1: Int, minScale: Float, maxScale: Float = Float.MAX_VALUE) {
            val nn = 1 shl zz
            for (ty in b0..b1) {
                if (ty < 0 || ty >= nn) continue
                for (tx in a0..a1) {
                    val sc = onScreen((tx + 0.5) * size, (ty + 0.5) * size, size)
                    if (sc <= 0f || sc < minScale || sc > maxScale) continue
                    val bmp = tile(src, zz, ((tx % nn) + nn) % nn, ty)
                    val left = floor(tx * size.toDouble() - x0).toFloat()
                    val top = floor(ty * size.toDouble() - y0).toFloat()
                    // whole pixels plus 1 px overlap so no hairline seams show between tiles
                    rf.set(left, top, left + size.roundToInt() + 1f, top + size.roundToInt() + 1f)
                    if (bmp != null) { c.drawBitmap(bmp, null, rf, tilePaint); drawn++ }
                }
            }
        }
        if (tilted && z > 3) {
            // one zoom level coarser (a quarter of the tiles) under everything: the far road, and a quick first
            // picture of the near road until its sharp tiles are drawn on top
            val cs = ts * 2f
            drawTiles(z - 1, cs, floor((tx0 * ts) / cs).toInt(), floor(((tx1 + 1) * ts) / cs).toInt(),
                floor((ty0 * ts) / cs).toInt(), floor(((ty1 + 1) * ts) / cs).toInt(), 0f)
            drawTiles(z, ts, tx0, tx1, ty0, ty1, 0.55f)
        } else drawTiles(z, ts, tx0, tx1, ty0, ty1, 0f)
        lastDrawn = drawn; lastInfo = "z=$z mode=$mode rotate=$rotate tilt=$tiltDeg offline=$offline tiles=$tx0..$tx1,$ty0..$ty1 ts=$ts"
        if (drawn == 0 && !offline) text(c, "Loading map… (needs internet the first time)", w / 2, h * 0.3f)
        fun sx(lo: Double) = (ux(lo) * world - x0).toFloat()
        fun sy(la: Double) = (uy(la) * world - y0).toFloat()

        // route
        if (r != null && r.size >= 2) {
            path.reset()
            val from = routeFrom.coerceIn(0, r.size - 2)
            val hd = routeHead
            if (hd != null && from > 0) { path.moveTo(sx(hd[1]), sy(hd[0])); path.lineTo(sx(r[from][1]), sy(r[from][0])) }
            else path.moveTo(sx(r[from][1]), sy(r[from][0]))
            for (i in from + 1 until r.size) path.lineTo(sx(r[i][1]), sy(r[i][0]))
            p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
            if (googleStyle) {
                // Google Maps' route: wide blue band with a darker edge, a little wider than the road under it
                p.strokeWidth = S.p(16f); p.color = if (C.night) 0xFF1A4FA3.toInt() else 0xFF1558C0.toInt(); c.drawPath(path, p)
                p.strokeWidth = S.p(11.5f); p.color = NAV_BLUE; c.drawPath(path, p)
            } else {
                p.strokeWidth = S.p(8f); p.color = C.BG; c.drawPath(path, p)
                p.strokeWidth = S.p(5f); p.color = C.accent; c.drawPath(path, p)
            }
            p.style = Paint.Style.FILL
            if (from == 0) { p.color = C.BLUE; c.drawCircle(sx(r[0][1]), sy(r[0][0]), S.p(7f), p) }
            p.color = if (googleStyle) 0xFFEA4335.toInt() else C.accent; c.drawCircle(sx(r.last()[1]), sy(r.last()[0]), S.p(7f), p)
        }
        mark?.let { m ->
            p.style = Paint.Style.FILL; p.color = C.BG
            c.drawCircle(sx(m[1]), sy(m[0]), S.p(9f), p)
            p.color = 0xFFFFFFFF.toInt(); c.drawCircle(sx(m[1]), sy(m[0]), S.p(6f), p)
        }
        // parking spot
        if (showParking && Parking.has && (mode != 0 || lat.isNaN() || Trips.dist(Parking.lat, Parking.lon, lat, lon) > 30)) {
            val px = sx(Parking.lon); val py = sy(Parking.lat)
            if (px > -50 && px < w + 50 && py > -50 && py < h + 50) {
                p.style = Paint.Style.FILL
                p.color = C.BLUE
                rf.set(px - S.p(13f), py - S.p(13f), px + S.p(13f), py + S.p(13f))
                c.drawRoundRect(rf, S.p(6f), S.p(6f), p)
                p.color = 0xFFFFFFFF.toInt(); p.textAlign = Paint.Align.CENTER; p.typeface = F.bold; p.textSize = S.p(17f)
                c.drawText("P", px, py + S.p(6f), p)
                p.textAlign = Paint.Align.LEFT
            }
        }
        c.restore()
        if (tilted) {
            // the far edge fades into the background instead of ending in a hard line
            val fh = h * 0.30f
            p.style = Paint.Style.FILL
            p.shader = android.graphics.LinearGradient(0f, 0f, 0f, fh, C.MAP_BG, (C.MAP_BG and 0x00FFFFFF), android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, fh, p)
            p.shader = null
        }
        // car marker: the navigation chevron (white outline, soft shadow, direction cone and glow)
        val mk = marker
        if (mode == 0 && rotate && mk != null) {
            // small rendered Sonata seen from behind, road straight up from it
            val cw = S.p(56f); val ch = cw * mk.height / mk.width
            p.style = Paint.Style.FILL
            rf.set(ax - cw / 2, ay - ch * 0.6f, ax + cw / 2, ay + ch * 0.4f)
            c.drawBitmap(mk, null, rf, tilePaint)
            Plate.draw(context, c, "rear", rf, mk.width, mk.height)
        } else if (mode == 0 || (mode == 1 && !lat.isNaN())) {
            // whole-route view too: the arrow where the car is
            val k = S.p(if (googleStyle) 1.45f else 1f)
            c.save()
            if (mode == 0) c.translate(ax, ay) else c.translate(sx(lon), sy(lat))
            c.rotate(if (rotate) 0f else bearing)
            p.style = Paint.Style.FILL
            // direction cone
            val arrowColor = if (googleStyle) NAV_BLUE else C.accent
            if (!(googleStyle && rotate)) {
                // direction cone (Google shows none while the map turns with the car)
                p.shader = android.graphics.LinearGradient(0f, 0f, 0f, -70f * k, withAlpha(arrowColor, 0.38f), withAlpha(arrowColor, 0f), android.graphics.Shader.TileMode.CLAMP)
                path.reset(); path.moveTo(0f, 0f); path.lineTo(-34f * k, -70f * k); path.lineTo(34f * k, -70f * k); path.close()
                c.drawPath(path, p)
                p.shader = null
            }
            // glow
            p.color = withAlpha(arrowColor, 0.20f)
            c.drawCircle(0f, 0f, 24f * k, p)
            // chevron
            path.reset()
            path.moveTo(0f, -17f * k); path.lineTo(13f * k, 14f * k); path.lineTo(0f, 7f * k); path.lineTo(-13f * k, 14f * k); path.close()
            p.setShadowLayer(6f * k, 0f, 2f * k, 0x88000000.toInt())
            p.color = 0xFFFFFFFF.toInt()
            p.style = Paint.Style.STROKE; p.strokeWidth = 5f * k; p.strokeJoin = Paint.Join.ROUND
            c.drawPath(path, p)
            p.clearShadowLayer()
            p.style = Paint.Style.FILL
            p.color = arrowColor
            c.drawPath(path, p)
            c.restore()
        }
        // attribution
        p.style = Paint.Style.FILL
        p.typeface = F.regular
        p.textSize = S.p(10f)
        p.color = C.MUTED
        c.drawText(src.attribution, S.p(12f), h - S.p(10f), p)
    }

    private fun text(c: Canvas, t: String, x: Float, y: Float) {
        p.style = Paint.Style.FILL
        p.color = C.MUTED
        p.textAlign = Paint.Align.CENTER
        p.typeface = F.medium
        p.textSize = S.p(14f)
        c.drawText(t, x, y, p)
        p.textAlign = Paint.Align.LEFT
    }

    private fun tile(src: Src, z: Int, x: Int, y: Int): Bitmap? {
        val key = if (src.render != null) "${src.id}${OfflineMaps.tag}/$z/$x/$y" else "${src.id}/$z/$x/$y"
        mem.get(key)?.let { return it }
        if (pending.contains(key)) return null
        val failedAt = failed[key]
        if (failedAt != null && SystemClock.elapsedRealtime() - failedAt < 8_000) return null
        pending.add(key)
        pool.execute {
            try {
                val f = File(cacheDir, key.replace('/', '_'))
                var bmp: Bitmap? = null
                if (f.exists()) bmp = BitmapFactory.decodeFile(f.path) // offline tiles are kept too: drawn once, then quick
                val render = src.render
                if (bmp == null && render != null) {
                    bmp = render(z, x, y)
                    if (bmp != null) try {
                        cacheDir.mkdirs()
                        java.io.FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
                    } catch (_: Exception) {}
                    else bmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(C.MAP_BG) }
                }
                if (bmp == null) {
                    val con = URL(src.url(z, x, y)).openConnection() as HttpURLConnection
                    con.connectTimeout = 8000
                    con.readTimeout = 8000
                    con.setRequestProperty("User-Agent", UA)
                    val type = con.contentType ?: ""
                    if (con.responseCode == 200 && type.startsWith("image")) {
                        val bytes = con.inputStream.use { it.readBytes() }
                        bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) {
                            cacheDir.mkdirs()
                            f.writeBytes(bytes)
                        }
                    } else {
                        Diag.log("map ${src.id}: HTTP ${con.responseCode} $type")
                    }
                    con.disconnect()
                }
                if (bmp != null) {
                    srcFails.set(0)
                    mem.put(key, bmp)
                    postInvalidate()
                } else fail(src, key)
            } catch (e: Exception) {
                if (srcFails.get() < 3) Diag.log("map ${src.id} $key: ${e.javaClass.simpleName} ${e.message}")
                fail(src, key)
            } finally {
                pending.remove(key)
            }
        }
        return null
    }

    private fun fail(src: Src, key: String) {
        failed[key] = SystemClock.elapsedRealtime()
        val list = if (C.night) NIGHT else DAY
        if (srcFails.incrementAndGet() >= 8 && list[srcIdx] === src && srcIdx < list.size - 1) {
            srcIdx++
            srcFails.set(0)
            failed.clear()
            Diag.log("map: switching to ${list[srcIdx].id}")
            postInvalidate()
        }
    }

    private class Src(val id: String, val maxZ: Int, val attribution: String, val dark: Boolean,
                      val render: ((Int, Int, Int) -> Bitmap?)? = null, val url: (Int, Int, Int) -> String)

    companion object {
        /** Google Maps' route and arrow blue. */
        val NAV_BLUE = 0xFF4A8CF7.toInt()
        const val UA = "DriveLauncher/0.2 (personal car head-unit launcher; github.com/to0olate2-wq/Headunit)"
        private val NIGHT = listOf(
            Src("esridg", 16, "Esri, HERE, Garmin, © OpenStreetMap contributors", false) { z, x, y ->
                "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/$z/$y/$x"
            },
            Src("osm", 19, "© OpenStreetMap contributors", true) { z, x, y -> "https://tile.openstreetmap.org/$z/$x/$y.png" },
        )
        private val DAY = listOf(
            Src("esrilg", 16, "Esri, HERE, Garmin, © OpenStreetMap contributors", false) { z, x, y ->
                "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Light_Gray_Base/MapServer/tile/$z/$y/$x"
            },
            Src("osm", 19, "© OpenStreetMap contributors", false) { z, x, y -> "https://tile.openstreetmap.org/$z/$x/$y.png" },
        )
        /** Offline map tiles (drawn on the unit); the key changes when map files change. */
        // offline: drawn in Google-like colours by our own styles (no colour inversion at night)
        private val OFF_DAY = Src("off", 19, "© OpenStreetMap contributors · offline map", false, { z, x, y -> OfflineMaps.render(z, x, y, false) }) { _, _, _ -> "" }
        private val OFF_NIGHT = Src("offn", 19, "© OpenStreetMap contributors · offline map", false, { z, x, y -> OfflineMaps.render(z, x, y, true) }) { _, _, _ -> "" }
        @Volatile private var srcIdx = 0
        private val srcFails = AtomicInteger(0)
        /** How much bigger the offline map is drawn than a plain 256-px tile map (OfflineMaps renders at this size). */
        const val OFF_MAG = 1.5f
        /** Tile pictures kept in memory: at most 48 MB (offline tiles are bigger). */
        private val mem = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
        private val pending: MutableSet<String> = Collections.synchronizedSet(HashSet())
        /** Tiles still being fetched or drawn (tests wait for 0). */
        fun pendingTiles() = pending.size
        private val failed = ConcurrentHashMap<String, Long>()
        private val pool = Executors.newFixedThreadPool(3)

        /** Inverted, hue-rotated and dimmed: turns light OpenStreetMap tiles into a dark map. */
        private val DARK = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f,
        )).apply {
            postConcat(ColorMatrix(floatArrayOf(
                -0.574f, 1.430f, 0.144f, 0f, 0f, 0.426f, 0.430f, 0.144f, 0f, 0f,
                0.426f, 1.430f, -0.856f, 0f, 0f, 0f, 0f, 0f, 1f, 0f,
            )))
            postConcat(ColorMatrix(floatArrayOf(
                0.85f, 0f, 0f, 0f, 12f, 0f, 0.85f, 0f, 0f, 14f, 0f, 0f, 0.85f, 0f, 18f, 0f, 0f, 0f, 1f, 0f,
            )))
        })

        /** Keep the disk cache under ~4000 tiles. */
        fun prune(ctx: Context) {
            pool.execute {
                try {
                    File(ctx.cacheDir, "tiles").deleteRecursively()
                    val files = File(ctx.cacheDir, "tiles2").listFiles() ?: return@execute
                    if (files.size > 4000) {
                        files.sortBy { it.lastModified() }
                        for (i in 0 until files.size - 3000) files[i].delete()
                    }
                } catch (_: Exception) {
                }
            }
        }
    }
}

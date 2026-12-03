package app.drivelauncher

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * A place shared from the phone (0.6.30): Google Maps and Apple Maps links, or text that contains one.
 *
 * The phone shares the link (WhatsApp, a browser, the share sheet), the launcher opens it, works out the
 * place and shows the route preview. Short links (maps.app.goo.gl, goo.gl/maps) are followed one redirect at a
 * time, only to Google and Apple hosts, until a coordinate shows up. Nothing here touches the screen: the
 * network part runs off the main thread (see `MainActivity.openShared`) and the parsing is plain Kotlin.
 *
 * Never tried on the head unit; the parsing is covered by `ShareLinkTest`.
 */
object ShareLink {
    /** A place found in a link. [lat]/[lon] are NaN when the link only has a name or an address. */
    class Spot(val name: String, val lat: Double, val lon: Double) {
        val hasPoint: Boolean get() = !lat.isNaN() && !lon.isNaN()
    }

    /** What came out: a place to drive to, or a sentence for the owner saying why not. */
    class Result(val dest: Dest?, val error: String = "")

    /** One answer from a server: where it points next (a redirect), or the start of the page. */
    class Hop(val next: String?, val body: String?)

    private const val MAX_HOPS = 6
    private val URL_RE = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val GEO_RE = Regex("""geo:[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val PAIR_RE = Regex("""^\s*(-?\d{1,2}(?:\.\d+)?)\s*[, ]\s*(-?\d{1,3}(?:\.\d+)?)\s*$""")
    private val PAIR_IN_RE = Regex("""(-?\d{1,2}\.\d+)\s*,\s*(-?\d{1,3}\.\d+)""")
    private val PIN_RE = Regex("""!3d(-?\d{1,2}\.\d+)!4d(-?\d{1,3}\.\d+)""")
    private val AT_RE = Regex("""@(-?\d{1,2}\.\d+),(-?\d{1,3}\.\d+)""")
    private val GOOGLE_HOST = Regex("""(^|\.)google\.[a-z]{2,3}(\.[a-z]{2})?$""")

    // ---------------------------------------------------------------- what was shared

    /** The text to work with from an incoming intent: a VIEW link, or the text of a SEND. Null when neither. */
    fun textOf(action: String?, data: String?, extra: String?): String? {
        val t = when (action) {
            "android.intent.action.VIEW" -> data
            "android.intent.action.SEND" -> extra
            else -> null
        }
        return t?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** The first web link in [text], without the full stop or bracket people leave after it. */
    fun findUrl(text: String): String? =
        URL_RE.find(text)?.value?.trimEnd('.', ',', ';', ')', ']', '!', '?')

    /** Google's share text is "Place name", an address, then the link: the first line is the name. */
    fun nameBefore(text: String, url: String): String {
        val before = text.substringBefore(url).lines().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
        return if (before.length <= 80 && !before.startsWith("http")) before else ""
    }

    /** Only Google and Apple are followed: a link in a shared text must not make the unit visit any other site. */
    fun allowedHost(host: String): Boolean {
        val h = host.lowercase().removePrefix("www.")
        return h == "goo.gl" || h == "g.co" || h.endsWith(".goo.gl") || h == "apple.com" || h.endsWith(".apple.com") ||
            h == "apple.co" || GOOGLE_HOST.containsMatchIn(h)
    }

    // ---------------------------------------------------------------- reading one link

    private fun valid(la: Double, lo: Double) =
        la in -90.0..90.0 && lo in -180.0..180.0 && !(la == 0.0 && lo == 0.0)

    private fun pair(la: String, lo: String): DoubleArray? {
        val a = la.toDoubleOrNull() ?: return null
        val b = lo.toDoubleOrNull() ?: return null
        return if (valid(a, b)) doubleArrayOf(a, b) else null
    }

    /** "25.2, 55.3" (nothing else) as a point. */
    fun coordinates(s: String): DoubleArray? = PAIR_RE.find(s)?.let { pair(it.groupValues[1], it.groupValues[2]) }

    private fun dec(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }

    private fun params(query: String): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        for (kv in query.split('&')) {
            if (kv.isEmpty()) continue
            val i = kv.indexOf('=')
            val k = dec(if (i < 0) kv else kv.substring(0, i)).lowercase()
            if (k !in m) m[k] = dec(if (i < 0) "" else kv.substring(i + 1)).trim()
        }
        return m
    }

    /** A parameter that holds a point ("25.2,55.3", also "25.2,55.3(Label)") or a name; first of [keys] that has one. */
    private fun fromParams(p: Map<String, String>, keys: List<String>): Spot? {
        var named: String? = null
        for (k in keys) {
            val v = p[k]?.takeIf { it.isNotEmpty() } ?: continue
            val label = Regex("""\(([^)]*)\)\s*$""").find(v)?.groupValues?.get(1)?.trim().orEmpty()
            val bare = v.replace(Regex("""\([^)]*\)\s*$"""), "").trim()
            val c = coordinates(bare) ?: PAIR_IN_RE.find(bare)?.takeIf { bare.length < 40 }?.let { pair(it.groupValues[1], it.groupValues[2]) }
            if (c != null) return Spot(label, c[0], c[1])
            if (named == null) named = bare
        }
        return named?.let { Spot(it, Double.NaN, Double.NaN) }
    }

    /** The place in one link, no network. Null when the link says nothing about a place. */
    fun parseUrl(url: String): Spot? {
        val u = url.trim()
        if (u.startsWith("geo:", ignoreCase = true)) {
            val rest = u.substring(4).substringBefore('#')
            val head = rest.substringBefore('?').substringBefore(';')
            val q = params(rest.substringAfter('?', ""))
            val c = coordinates(head)?.takeIf { valid(it[0], it[1]) }
            val label = fromParams(q, listOf("q"))
            if (label != null && label.hasPoint) return label
            val name = label?.name.orEmpty()
            return if (c != null) Spot(name, c[0], c[1]) else if (name.isNotEmpty()) Spot(name, Double.NaN, Double.NaN) else null
        }
        val noScheme = u.substringAfter("://", u)
        val noFrag = noScheme.substringBefore('#')
        val hostPath = noFrag.substringBefore('?')
        val host = hostPath.substringBefore('/').lowercase().removePrefix("www.")
        val path = hostPath.substringAfter('/', "")
        val query = params(noFrag.substringAfter('?', ""))
        val whole = dec(u) // the !3d..!4d data block sometimes sits after the "#" or is percent-encoded

        return when {
            host == "maps.apple.com" || host.endsWith(".apple.com") && path.startsWith("maps") ->
                fromParams(query, listOf("coordinate", "ll", "daddr", "q", "sll", "address", "name"))?.let { s ->
                    if (s.hasPoint) Spot(query["name"].takeIf { !it.isNullOrBlank() } ?: s.name.ifEmpty { query["q"].orEmpty().takeIf { q -> coordinates(q) == null } ?: "" }, s.lat, s.lon)
                    else Spot(query["name"].takeIf { !it.isNullOrBlank() } ?: s.name, Double.NaN, Double.NaN)
                }
            (GOOGLE_HOST.containsMatchIn(host) && (path.startsWith("maps") || host.startsWith("maps."))) ||
                host == "goo.gl" || host.endsWith(".goo.gl") || host == "g.co" -> {
                val seg = path.split('/').filter { it.isNotEmpty() }
                val placeName = seg.indexOfFirst { it == "place" }.takeIf { it >= 0 }?.let { seg.getOrNull(it + 1) }
                    ?.takeIf { !it.startsWith("@") && !it.startsWith("data=") }?.let { dec(it).trim() }.orEmpty()
                val pins = PIN_RE.findAll(whole).toList()
                val pin = if (seg.contains("dir")) pins.lastOrNull() else pins.firstOrNull()
                val p = fromParams(query, listOf("destination", "daddr", "query", "q", "ll", "center"))
                val at = AT_RE.find(whole)
                when {
                    pin != null -> pair(pin.groupValues[1], pin.groupValues[2])?.let { Spot(placeName.ifEmpty { p?.name.orEmpty() }, it[0], it[1]) }
                    p != null && p.hasPoint -> Spot(p.name.ifEmpty { placeName }, p.lat, p.lon)
                    at != null && placeName.isNotEmpty() -> pair(at.groupValues[1], at.groupValues[2])?.let { Spot(placeName, it[0], it[1]) }
                    placeName.isNotEmpty() -> Spot(placeName, Double.NaN, Double.NaN)
                    p != null -> p
                    at != null -> pair(at.groupValues[1], at.groupValues[2])?.let { Spot("", it[0], it[1]) } // a map view, no place
                    else -> null
                }
            }
            else -> null
        }
    }

    /** Short links that only a redirect can open (Google's and Apple's own short hosts). */
    fun isShort(url: String): Boolean {
        val rest = url.substringAfter("://", "")
        val host = rest.substringBefore('/').substringBefore('?').lowercase().removePrefix("www.")
        val path = rest.substringAfter('/', "")
        return host == "goo.gl" || host.endsWith(".goo.gl") || host == "g.co" || host == "apple.co" ||
            (host == "maps.apple.com" && path.startsWith("p/"))
    }

    /** A coordinate in a page body, as a last resort for a link that answers 200 instead of redirecting. */
    fun parseBody(body: String): Spot? {
        PIN_RE.find(body)?.let { m -> pair(m.groupValues[1], m.groupValues[2])?.let { return Spot("", it[0], it[1]) } }
        Regex("""center=(-?\d{1,2}\.\d+)(?:%2C|,)(-?\d{1,3}\.\d+)""").find(body)?.let { m ->
            pair(m.groupValues[1], m.groupValues[2])?.let { return Spot("", it[0], it[1]) }
        }
        return null
    }

    // ---------------------------------------------------------------- following short links

    /** Where [cur] sends us: the next link (a redirect, a Google consent page's "continue" target) or a page body. */
    fun nextLink(cur: String, location: String?): String? {
        val loc = location?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val abs = try { URL(URL(cur), loc).toString() } catch (e: Exception) { return null }
        val host = abs.substringAfter("://").substringBefore('/').substringBefore('?').lowercase()
        if (host.startsWith("consent.google.")) { // EU consent page: the real link is in "continue"
            params(abs.substringAfter('?', ""))["continue"]?.takeIf { it.startsWith("http") }?.let { return it }
        }
        return abs
    }

    /** One real request: no automatic redirects, so each hop can be checked first. Run off the main thread. */
    fun fetch(url: String, userAgent: String): Hop {
        val con = URL(url).openConnection() as HttpURLConnection
        con.instanceFollowRedirects = false
        con.connectTimeout = 8_000; con.readTimeout = 8_000
        con.setRequestProperty("User-Agent", userAgent)
        con.setRequestProperty("Accept-Language", "en")
        try {
            val code = con.responseCode
            if (code in 300..399) return Hop(nextLink(url, con.getHeaderField("Location")), null)
            if (code != 200) throw IOException("server answered $code")
            val body = con.inputStream.bufferedReader().use { r ->
                val buf = CharArray(200_000)
                val n = r.read(buf)
                if (n > 0) String(buf, 0, n) else ""
            }
            return Hop(null, body)
        } finally { con.disconnect() }
    }

    /**
     * Turn what was shared into a place to drive to. Blocking: call from a worker thread.
     * [hop] and [search] are the network parts (replaced in tests); [lat]/[lon] bias a name search.
     */
    fun resolve(
        text: String,
        hop: (String) -> Hop,
        search: (String, Double, Double) -> List<Dest>,
        lat: Double = Double.NaN,
        lon: Double = Double.NaN,
    ): Result {
        val t = text.trim()
        coordinates(t)?.let { return Result(Dest(fmtPoint(it[0], it[1]), "Shared coordinates", it[0], it[1])) }
        val url = findUrl(t) ?: GEO_RE.find(t)?.value
            ?: return Result(null, "No map link in what was shared")
        val shared = nameBefore(t, url)
        var cur = url
        var spot = parseUrl(cur)
        var hops = 0
        val seen = HashSet<String>()
        while (spot?.hasPoint != true && isShort(cur) && hops < MAX_HOPS) {
            val host = cur.substringAfter("://").substringBefore('/').substringBefore('?').lowercase()
            if (!cur.startsWith("http", true) || !allowedHost(host)) return Result(null, "That link is not a Google or Apple Maps link")
            if (!seen.add(cur)) break
            val h = try { hop(cur) } catch (e: IOException) {
                return Result(null, "Couldn't open the link (no internet?): ${e.message ?: "network error"}")
            }
            hops++
            val next = h.next
            if (next == null) { // a page: look inside it once, then stop
                h.body?.let { b -> parseBody(b)?.let { s -> spot = Spot(spot?.name.orEmpty().ifEmpty { s.name }, s.lat, s.lon) } }
                break
            }
            cur = nextLink(cur, next) ?: break // also unwraps a Google consent page
            if (!cur.startsWith("http", true) || !allowedHost(cur.substringAfter("://").substringBefore('/').substringBefore('?')))
                return Result(null, "That link is not a Google or Apple Maps link")
            val s = parseUrl(cur)
            if (s != null) spot = if (spot != null && s.name.isEmpty()) Spot(spot!!.name, s.lat, s.lon) else s
        }
        val s = spot
        if (s != null && s.hasPoint) {
            val name = s.name.ifEmpty { shared }.ifEmpty { "Shared place" }
            return Result(Dest(name, "Shared link · " + fmtPoint(s.lat, s.lon), s.lat, s.lon))
        }
        val q = (s?.name?.takeIf { it.isNotEmpty() } ?: shared).trim()
        if (q.isEmpty()) return Result(null, "Couldn't find a place in that link")
        val found = try { search(q, lat, lon) } catch (e: IOException) {
            return Result(null, "Found “$q” in the link but searching needs internet")
        }
        val best = found.firstOrNull() ?: return Result(null, "Nothing found for “$q”")
        return Result(Dest(best.name, best.detail, best.lat, best.lon))
    }

    private fun fmtPoint(la: Double, lo: Double) = String.format(java.util.Locale.US, "%.5f, %.5f", la, lo)
}

package com.jason.roadtrip.net

import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import java.io.IOException
import java.net.URLDecoder

/**
 * Reads what Google Maps puts in a share link: one place, or whole directions with their stops and
 * the points the route was dragged through. The directions format isn't documented by Google, so
 * anything unexpected falls back to looking places up by name.
 */
object MapsShare {
    private val URL_RE = Regex("https?://\\S+")

    /** [stop] is a place the driver added; otherwise it's only a point that shapes the route. */
    class Point(val name: String, val at: LatLon?, val stop: Boolean)

    /** One place, a name to search for, or directions (first point = start, last = destination). */
    class Result(val place: Place? = null, val query: String? = null, val route: List<Point>? = null)

    fun read(text: String, resolve: (String) -> String = Http::resolve): Result? {
        val link = URL_RE.find(text)?.value
        val title = text.replace(URL_RE, "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        val full = link?.let { l -> runCatching { resolve(l) }.getOrDefault(l) }
        if (full != null) fromUrl(full, title.firstOrNull())?.let { return it }
        // Shared directions come with a page of written steps, which is no use as a search.
        return if (title.isEmpty() || title.size > 4) null else Result(query = title.joinToString(", ").take(200))
    }

    fun fromUrl(url: String, title: String?): Result? {
        directions(url)?.let { return if (it.size >= 2) Result(route = it) else null }
        val u = decode(url)
        val name = Regex("/maps/place/([^/@?]+)").find(u)?.groupValues?.get(1)?.trim()
        val pin = Regex("!3d(-?\\d+\\.\\d+)!4d(-?\\d+\\.\\d+)").find(u) ?: Regex("/@(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)").find(u)
        if (pin != null) {
            return place(title ?: name ?: "Shared place", LatLon(pin.groupValues[1].toDouble(), pin.groupValues[2].toDouble()))
        }
        val q = param(url, "q") ?: param(url, "query")
        if (q != null) return coords(q)?.let { place(title ?: "Shared place", it) } ?: Result(query = q)
        return name?.let { Result(query = it) }
    }

    /** Null when this isn't a directions link. */
    private fun directions(url: String): List<Point>? {
        val path = Regex("/maps/dir/([^?#]*)").find(url)?.groupValues?.get(1)
        if (!path.isNullOrEmpty()) {
            val parts = path.split("/")
            val names = parts.takeWhile { !it.startsWith("@") && !it.startsWith("data=") && !it.startsWith("am=") }
                .map { decode(it).trim() }.dropLastWhile { it.isEmpty() }
            val data = parts.firstOrNull { it.startsWith("data=") }?.let { decode(it.removePrefix("data=")) }
            val stops = data?.let { waypoints(it) }?.takeIf { it.size == names.size }
            val out = ArrayList<Point>()
            for ((i, n) in names.withIndex()) {
                out += Point(n.ifEmpty { "Your location" }, stops?.get(i)?.at ?: coords(n), true)
                stops?.get(i)?.through?.forEach { out += Point("", it, false) }
            }
            return out
        }
        // The documented form (?api=1&destination=...&waypoints=a|b) and the older one (?daddr=a+to:b).
        val old = param(url, "daddr")?.split(" to:")
        val dest = param(url, "destination") ?: old?.last() ?: return null
        val mid = param(url, "waypoints")?.split("|") ?: old?.dropLast(1) ?: emptyList()
        val from = param(url, "origin") ?: param(url, "saddr") ?: ""
        val all = listOf(from) + (mid + dest).filter { it.isNotBlank() }
        return all.map { s -> s.trim().let { Point(it.ifEmpty { "Your location" }, coords(it), true) } }
    }

    // ---- the "data=" part: !<field><type><value>, where type m opens a group of that many tokens ----

    private class Node(val id: Int, val type: Char, val value: String, val kids: List<Node>) {
        fun kid(id: Int, type: Char) = kids.firstOrNull { it.id == id && it.type == type }

        /** Field 1 is the longitude and field 2 the latitude. */
        fun latLon(): LatLon? {
            val lon = kid(1, 'd')?.value?.toDoubleOrNull() ?: return null
            val lat = kid(2, 'd')?.value?.toDoubleOrNull() ?: return null
            return if (lat in -90.0..90.0 && lon in -180.0..180.0) LatLon(lat, lon) else null
        }
    }

    private class Waypoint(val at: LatLon?, val through: List<LatLon>)

    private val TOKEN = Regex("(\\d+)([a-z])(.*)", RegexOption.DOT_MATCHES_ALL)

    private fun tree(tokens: List<String>): List<Node> {
        val out = ArrayList<Node>()
        var i = 0
        while (i < tokens.size) {
            val m = TOKEN.matchEntire(tokens[i++]) ?: continue
            val (id, type, v) = m.destructured
            val n = if (type == "m") (v.toIntOrNull() ?: 0).coerceIn(0, tokens.size - i) else 0
            out += Node(id.toIntOrNull() ?: 0, type[0], v, if (n > 0) tree(tokens.subList(i, i + n)) else emptyList())
            i += n
        }
        return out
    }

    private fun waypoints(data: String): List<Waypoint>? {
        fun find(l: List<Node>): List<Node>? {
            val w = l.filter { it.id == 1 && it.type == 'm' }
            if (w.size >= 2) return w
            return l.firstNotNullOfOrNull { find(it.kids) }
        }
        return find(tree(data.split("!").filter { it.isNotEmpty() }))?.map { w ->
            Waypoint(w.kid(2, 'm')?.latLon(), w.kids.filter { it.id == 3 && it.type == 'm' }.mapNotNull { it.kid(1, 'm')?.latLon() })
        }
    }

    // ---- turning names into places ----

    /**
     * Fills in coordinates for points that came by name only. Throws when one can't be found, except the
     * start: that falls back to null, meaning the phone's own location, which is where a shared route
     * nearly always starts. A wrong guess there would move the whole trip.
     */
    fun locate(route: List<Point>, near: LatLon?, find: (String, LatLon?) -> List<Place> = Search::find): List<Point> {
        var last = near
        return route.mapIndexed { i, p ->
            val at = p.at ?: if (i == 0) start(p.name, near, find) else {
                lookUp(p.name, last, find) ?: throw IOException("Couldn't find \"${p.name}\". Try dropping it from the route.")
            }
            last = at ?: last
            Point(p.name, at, p.stop)
        }
    }

    private fun start(name: String, near: LatLon?, find: (String, LatLon?) -> List<Place>): LatLon? {
        if (name == "Your location") return null
        return runCatching { lookUp(name, near, find) }.getOrNull()
    }

    private val PROVINCES = mapOf(
        "AB" to "Alberta", "BC" to "British Columbia", "MB" to "Manitoba", "NB" to "New Brunswick",
        "NL" to "Newfoundland and Labrador", "NS" to "Nova Scotia", "NT" to "Northwest Territories", "NU" to "Nunavut",
        "ON" to "Ontario", "PE" to "Prince Edward Island", "QC" to "Quebec", "SK" to "Saskatchewan", "YT" to "Yukon",
    )

    /** Google writes "Business, 12 Street, City, MB R7A 1A1"; the search does better without some of that. */
    private fun lookUp(name: String, near: LatLon?, find: (String, LatLon?) -> List<Place>): LatLon? {
        val clean = name.replace(Regex("\\b[A-Z]\\d[A-Z] ?\\d[A-Z]\\d\\b"), "").replace(Regex("\\s+,|,\\s*$"), "").trim()
        val parts = clean.split(",").map { it.trim() }.filter { it.isNotEmpty() && it != "Canada" && it != "USA" }
        val last = parts.lastOrNull() ?: return null
        val province = PROVINCES[last] ?: last.takeIf { it in PROVINCES.values }
        val town = if (parts.size < 2) null else if (province != null) parts[parts.size - 2] else last.takeIf { it.length > 2 }
        // The search happily answers with a street of the same name in another city.
        fun fits(p: Place): Boolean {
            if (p.detail.isEmpty()) return true
            val all = "${p.name}, ${p.detail}"
            return (town == null || all.contains(town, true)) && (province == null || all.contains(province, true))
        }
        val tries = listOfNotNull(clean, clean.substringAfter(", ", ""), town?.let { if (province != null) "$it, $province" else it })
            .filter { it.isNotBlank() }.distinct()
        for (q in tries) find(q, near).firstOrNull { fits(it) }?.let { return LatLon(it.lat, it.lon) }
        return null
    }

    /** The name without the address behind it, for lists. */
    fun shortName(n: String) = if (coords(n) != null) "Dropped pin" else n.substringBefore(",").trim()

    /** True when the shared start is somewhere other than where the phone is. */
    fun startsElsewhere(start: LatLon?, here: LatLon?) = start != null && (here == null || Geo.km(start, here) > 5)

    private fun place(n: String, p: LatLon) = Result(place = Place(n, "From Google Maps", p.lat, p.lon))

    private fun decode(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun param(url: String, k: String) =
        Regex("[?&]$k=([^&#]*)").find(url)?.groupValues?.get(1)?.let { decode(it) }?.takeIf { it.isNotBlank() }

    private fun coords(s: String): LatLon? =
        Regex("^\\s*(-?\\d{1,2}(?:\\.\\d+)?),\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*$").find(s)
            ?.let { LatLon(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }
}

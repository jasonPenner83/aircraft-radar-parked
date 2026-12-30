package com.jason.roadtrip.net

import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Road
import com.jason.roadtrip.core.RoadReport
import com.jason.roadtrip.core.Route
import org.json.JSONArray
import org.json.JSONObject

/**
 * Winter road conditions, closures and incidents from the provinces' 511 services. The provinces' own
 * interfaces want a registered key; Esri Canada republishes them as open map layers every 15 minutes.
 */
object Roads {
    /** Some provinces date their reports by the day only, so this leaves room for that. */
    private const val MAX_AGE = 2 * 86400L
    private const val BASE = "https://services.arcgis.com/wjcPoefzjpzCgffS/ArcGIS/rest/services"

    /** For [Province.direct]; blank when the driver hasn't got one. */
    @Volatile var key = ""

    /** [direct] is the province's own interface, used when there's a key for it. */
    class Province(val name: String, val service: String, val west: Double, val east: Double, val direct: String? = null)

    /** Rough east-west extents. An overlap only costs an extra question. */
    val PROVINCES = listOf(
        Province("Manitoba", "Manitoba_511", -102.1, -95.1),
        Province("Saskatchewan", "Saskatchewan_Highway_Hotline", -110.1, -101.3, "https://hotline.gov.sk.ca/api/v2/get"),
        Province("Alberta", "Alberta511", -120.1, -109.9),
        Province("Ontario", "Ontario_511", -95.3, -74.3),
    )

    fun along(route: Route) = PROVINCES.filter { v -> route.pts.any { it.lon in v.west..v.east && it.lat > 41 } }

    /** Null when no province answered. */
    fun load(route: Route, now: Long): RoadReport? {
        val all = along(route)
        val roads = ArrayList<Road>()
        val missing = ArrayList<String>()
        for (v in all) runCatching { roads += read(v, route, now) }.onFailure {
            android.util.Log.w("RoadTrip", "${v.service}: ${it.message}")
            missing += v.name
        }
        return if (all.isNotEmpty() && missing.size == all.size) null else RoadReport(now, merge(roads), missing)
    }

    /** Throws when a province's reports are out of date: an old "bare" is worse than nothing. */
    private fun read(v: Province, route: Route, now: Long): List<Road> {
        if (v.direct != null && key.isNotEmpty()) runCatching { return parse(fresh(direct(v.direct), now), route, now) }
            .onFailure { android.util.Log.w("RoadTrip", "${v.service} direct: ${it.message}") }
        return parse(fresh(fetch(v, route), now), route, now)
    }

    /** Checks that some condition was updated in the last two days, and drops conditions older than that. */
    fun fresh(bodies: List<String>, now: Long): List<String> {
        var conditions = 0
        var recent = 0
        val out = bodies.map { body ->
            val o = JSONObject(body)
            val fs = o.getJSONArray("features")
            val keep = (0 until fs.length()).map { fs.getJSONObject(it) }.filter {
                val p = it.getJSONObject("properties")
                if (primary(p).isEmpty()) return@filter true
                conditions++
                (time(p.any("LastUpdated")) > now - MAX_AGE).also { ok -> if (ok) recent++ }
            }
            o.put("features", JSONArray(keep)).toString()
        }
        if (conditions > 0 && recent == 0) throw java.io.IOException("reports are out of date")
        return out
    }

    /** The province's own lists, reshaped to look like the map layers. */
    internal fun direct(base: String): List<String> = listOf("winterroads", "event").map { what ->
        reshape(Http.get("$base/$what?format=json&key=${enc(key)}"))
    }

    internal fun reshape(body: String): String {
        val a = JSONArray(body)
        val fs = JSONArray()
        for (i in 0 until a.length()) {
            val p = a.getJSONObject(i)
            val line = p.any("EncodedPolyline")
            val g = JSONObject()
            if (line.isNotEmpty()) g.put("type", "LineString").put("coordinates", JSONArray(Geo.decodePolyline(line, 1e5).map { JSONArray().put(it.lon).put(it.lat) }))
            else if (p.has("Latitude")) g.put("type", "Point").put("coordinates", JSONArray().put(p.getDouble("Longitude")).put(p.getDouble("Latitude")))
            else continue
            fs.put(JSONObject().put("geometry", g).put("properties", p))
        }
        return JSONObject().put("features", fs).toString()
    }

    /** The condition and event layers near the route, as GeoJSON. */
    internal fun fetch(v: Province, route: Route): List<String> {
        val layers = JSONObject(Http.get("$BASE/${v.service}/FeatureServer?f=json")).getJSONArray("layers")
        val ids = (0 until layers.length()).map { layers.getJSONObject(it) }
            .filter { it.getString("name").let { n -> n.contains("RoadCondition", true) || n.contains("Event", true) } }.map { it.getInt("id") }
        if (ids.isEmpty()) throw java.io.IOException("no road layers")
        val here = route.pts.filter { it.lon in (v.west - .3)..(v.east + .3) }
        val path = JSONArray(Geo.simplify(here, .3).map { JSONArray().put(it.lon).put(it.lat) })
        val line = JSONObject().put("paths", JSONArray().put(path)).put("spatialReference", JSONObject().put("wkid", 4326))
        return ids.map { id ->
            val form = mapOf(
                "where" to "1=1", "outFields" to "*", "geometry" to line.toString(), "geometryType" to "esriGeometryPolyline",
                "inSR" to "4326", "spatialRel" to "esriSpatialRelIntersects", "distance" to "700", "units" to "esriSRUnit_Meter", "f" to "geojson",
            ).entries.joinToString("&") { "${it.key}=${enc(it.value)}" }
            Http.post("$BASE/${v.service}/FeatureServer/$id/query", form, "application/x-www-form-urlencoded").also {
                if (!JSONObject(it).has("features")) throw java.io.IOException(it.take(200))
            }
        }
    }

    private fun JSONObject.any(vararg keys: String): String {
        for (k in keys) if (has(k) && !isNull(k)) optString(k).trim().let { if (it.isNotEmpty() && it != "null") return it }
        return ""
    }

    /** Times come as Unix seconds, milliseconds or an ISO date. 0 = not given. */
    fun time(s: String): Long {
        if (Regex("\\d{4}-\\d\\d-\\d\\d").matches(s)) return java.time.LocalDate.parse(s).toEpochDay() * 86400
        s.toDoubleOrNull()?.toLong()?.let { return if (it > 100_000_000_000L) it / 1000 else it }
        return runCatching { java.time.OffsetDateTime.parse(s).toEpochSecond() }.getOrDefault(0L)
    }

    fun parse(bodies: List<String>, route: Route, now: Long): List<Road> = bodies.flatMap { body ->
        val fs = JSONObject(body).getJSONArray("features")
        (0 until fs.length()).mapNotNull { i ->
            val f = fs.getJSONObject(i)
            val p = f.optJSONObject("properties") ?: return@mapNotNull null
            val g = f.optJSONObject("geometry") ?: return@mapNotNull null
            if (primary(p).isNotEmpty()) condition(p, g, route) else event(p, g, route, now)
        }
    }

    private fun primary(p: JSONObject) = p.any("Primary_Condition", "Primary Condition", "PrimaryCondition", "Condition")

    /** Alberta shortens its words: "Ptly Cvd Snw". */
    private val SHORT = mapOf("cvd" to "covered", "ptly" to "partly", "snw" to "snow", "pckd" to "packed", "trvl" to "travel", "rcmnd" to "recommended", "vis" to "visibility")
    fun plain(s: String) = s.split(" ").joinToString(" ") { SHORT[it.lowercase()] ?: it }.trim().replaceFirstChar { it.uppercase() }

    private fun condition(p: JSONObject, g: JSONObject, route: Route): Road? {
        val primary = plain(primary(p))
        val low = primary.lowercase()
        if (low.isEmpty() || "not available" in low || "no report" in low || "seasonal" in low) return null
        val (a, b) = stretch(points(g), route) ?: return null
        val more = p.any("Secondary_Conditions", "Secondary Conditions", "SecondaryConditions").trim('[', ']').split(",").map { plain(it.trim().trim('"')) }.filter { it.isNotEmpty() && !it.equals("none", true) }
        val seen = p.any("Visibility")
        val poor = seen.contains("poor", true) || seen.contains("reduced", true)
        val risk = when {
            "closed" in low || "not recommended" in low || "impass" in low || ("travel" in low && "not" in low) -> Risk.SEVERE
            low.startsWith("bare") || low.startsWith("dry") || low.startsWith("wet") || low.startsWith("good") -> if (poor) Risk.CAUTION else Risk.OK
            else -> Risk.CAUTION
        }
        return Road(a, b, risk, primary, more + (if (poor) listOf("poor visibility") else emptyList()), p.any("RoadwayName"), time(p.any("LastUpdated")), false)
    }

    private fun event(p: JSONObject, g: JSONObject, route: Route, now: Long): Road? {
        val type = p.any("EventType")
        val words = p.any("Description", "Details", "Comment").replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
        val low = "$type ${p.any("EventSubType")} ${p.any("LanesAffected")} $words".lowercase()
        val shut = p.optString("IsFullClosure").lowercase() in listOf("true", "1") || type.contains("closure", true) ||
            Regex("(road|highway|all lanes|both directions) (is |are )?(currently )?(closed|blocked)").containsMatchIn(low)
        val crash = type.contains("accident", true) || type.contains("incident", true)
        // Roadwork that leaves the road open isn't worth a line on a long drive.
        if (!shut && !crash) return null
        if (time(p.any("StartDate")) > now + 86400 || time(p.any("PlannedEndDate")).let { it in 1 until now }) return null
        val at = points(g)
        val (a, b) = if (at.size == 1) route.snap(at[0]).let { if (it.offKm > .25) null else it.km to it.km } ?: return null
            else stretch(at, route) ?: return null
        val way = p.any("DirectionOfTravel").lowercase().takeIf { it.endsWith("bound") }
        return Road(a, b, if (shut) Risk.SEVERE else Risk.CAUTION, if (shut) "Closure" else "Incident",
            listOfNotNull(way, words.take(220).ifEmpty { null }), p.any("RoadwayName"), time(p.any("LastUpdated")), true)
    }

    private fun points(g: JSONObject): List<LatLon> {
        val c = g.optJSONArray("coordinates") ?: return emptyList()
        fun pt(a: JSONArray) = LatLon(a.getDouble(1), a.getDouble(0))
        fun line(a: JSONArray) = (0 until a.length()).map { pt(a.getJSONArray(it)) }
        return when (g.optString("type")) {
            "Point" -> listOf(pt(c))
            "LineString", "MultiPoint" -> line(c)
            "MultiLineString" -> (0 until c.length()).flatMap { line(c.getJSONArray(it)) }
            else -> emptyList()
        }
    }

    /** The part of the route that runs along [line], or null when the two only cross or touch. */
    fun stretch(line: List<LatLon>, route: Route): Pair<Double, Double>? {
        val hits = ArrayList<Double>()
        for ((i, p) in line.withIndex()) {
            // Long straight pieces are filled in, so a few far-apart points still show the overlap.
            val q = line.getOrNull(i + 1)
            val n = if (q == null) 1 else (Geo.km(p, q) / .5).toInt().coerceIn(1, 40)
            for (k in 0 until n) {
                val t = k / n.toDouble()
                val s = if (q == null) p else LatLon(p.lat + (q.lat - p.lat) * t, p.lon + (q.lon - p.lon) * t)
                route.snap(s).let { if (it.offKm < .2) hits += it.km }
            }
        }
        if (hits.size < 3) return null
        hits.sort()
        // The longest run without a big hole.
        var best = 0.0 to 0.0
        var from = hits[0]
        for (i in 1..hits.size) {
            if (i < hits.size && hits[i] - hits[i - 1] < 3) continue
            if (hits[i - 1] - from > best.second - best.first) best = from to hits[i - 1]
            if (i < hits.size) from = hits[i]
        }
        return if (best.second - best.first < 1) null else best
    }

    /** One line per stretch of the same condition, however many pieces the province reports it in. */
    fun merge(l: List<Road>): List<Road> {
        val out = ArrayList<Road>()
        for (r in l.filter { !it.event }.sortedBy { it.from }) {
            val p = out.lastOrNull()
            if (p != null && p.title == r.title && p.risk == r.risk && r.from - p.to < 8) {
                out[out.size - 1] = Road(p.from, maxOf(p.to, r.to), p.risk, p.title, (p.more + r.more).distinct(),
                    if (p.road == r.road) p.road else "", minOf(p.updated, r.updated), false)
            } else out += r
        }
        return (out + l.filter { it.event }.distinctBy { it.title + it.more + it.from.toInt() }).sortedBy { it.from }
    }
}

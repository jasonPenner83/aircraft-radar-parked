package com.jason.roadtrip.net

import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Poi
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Town
import com.jason.roadtrip.core.Wx
import com.jason.roadtrip.core.WxPoint
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

data class Place(val name: String, val detail: String, val lat: Double, val lon: Double)

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
private fun f5(d: Double) = String.format(Locale.US, "%.5f", d)
private fun f4(d: Double) = String.format(Locale.US, "%.4f", d)
private fun JSONObject.str(k: String) = if (isNull(k)) "" else optString(k, "").trim()

/** Place search: Photon (OpenStreetMap data). */
object Search {
    fun find(q: String, near: LatLon?): List<Place> {
        val bias = near?.let { "&lat=${f5(it.lat)}&lon=${f5(it.lon)}&zoom=6&location_bias_scale=0.3" } ?: ""
        return parse(Http.get("https://photon.komoot.io/api/?limit=8&lang=en&q=${enc(q)}$bias"))
    }

    fun parse(body: String): List<Place> {
        val a = JSONObject(body).getJSONArray("features")
        return (0 until a.length()).mapNotNull { i ->
            val f = a.getJSONObject(i)
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            val p = f.getJSONObject("properties")
            val street = listOf(p.str("housenumber"), p.str("street")).filter { it.isNotEmpty() }.joinToString(" ")
            val name = p.str("name").ifEmpty { street }.ifEmpty { return@mapNotNull null }
            val detail = listOf(street, p.str("city"), p.str("state"), p.str("country"))
                .filter { it.isNotEmpty() && it != name }.distinct().joinToString(", ")
            Place(name, detail, c.getDouble(1), c.getDouble(0))
        }.distinctBy { it.name + it.detail }
    }
}

/** Reads the place out of something shared from Google Maps. */
object MapsShare {
    private val URL_RE = Regex("https?://\\S+")

    /** A place with coordinates, or a name to search for, or null. */
    class Result(val place: Place?, val query: String?)

    fun read(text: String, resolve: (String) -> String = Http::resolve): Result? {
        val link = URL_RE.find(text)?.value
        val title = text.replace(URL_RE, "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        val full = link?.let { l -> runCatching { resolve(l) }.getOrDefault(l) }
        if (full != null) fromUrl(full, title.firstOrNull())?.let { return it }
        return if (title.isEmpty()) null else Result(null, title.joinToString(", ").take(200))
    }

    fun fromUrl(url: String, title: String?): Result? {
        val u = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        // Directions link: the last place named after /dir/ is the destination.
        val dir = Regex("/maps/dir/([^?]*)").find(u)?.groupValues?.get(1)
            ?.split("/")?.takeWhile { !it.startsWith("@") && !it.startsWith("data=") }?.lastOrNull { it.isNotBlank() }
        if (dir != null) return coords(dir)?.let { named(title ?: "Shared place", it) } ?: Result(null, dir.trim())
        val name = Regex("/maps/place/([^/@?]+)").find(u)?.groupValues?.get(1)?.replace('+', ' ')?.trim()
        val pin = Regex("!3d(-?\\d+\\.\\d+)!4d(-?\\d+\\.\\d+)").find(u) ?: Regex("/@(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)").find(u)
        if (pin != null) {
            return named(title ?: name ?: "Shared place", LatLon(pin.groupValues[1].toDouble(), pin.groupValues[2].toDouble()))
        }
        val q = Regex("[?&](?:q|query|destination|daddr)=([^&]+)").find(u)?.groupValues?.get(1)?.replace('+', ' ')
        if (q != null) return coords(q)?.let { named(title ?: "Shared place", it) } ?: Result(null, q)
        return name?.let { Result(null, it) }
    }

    private fun named(n: String, p: LatLon) = Result(Place(n, "From Google Maps", p.lat, p.lon), null)

    private fun coords(s: String): LatLon? =
        Regex("^\\s*(-?\\d{1,2}(?:\\.\\d+)?),\\s*(-?\\d{1,3}(?:\\.\\d+)?)\\s*$").find(s)
            ?.let { LatLon(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }
}

/** Routes and speed limits: Valhalla on FOSSGIS's public server, with FOSSGIS's OSRM as the fallback. */
object Router {
    private const val VALHALLA = "https://valhalla1.openstreetmap.de"

    fun route(from: LatLon, to: LatLon): Route {
        val req = JSONObject()
            .put("costing", "auto")
            .put("units", "kilometers")
            .put("directions_type", "maneuvers")
            .put("locations", JSONArray()
                .put(JSONObject().put("lat", from.lat).put("lon", from.lon))
                .put(JSONObject().put("lat", to.lat).put("lon", to.lon)))
        val first = try {
            return parseValhalla(Http.post("$VALHALLA/route", req.toString(), "application/json"))
        } catch (e: Exception) {
            e
        }
        try {
            // Valhalla refuses very long routes; OSRM doesn't.
            return parseOsrm(Http.get("https://routing.openstreetmap.de/routed-car/route/v1/driving/" +
                "${f5(from.lon)},${f5(from.lat)};${f5(to.lon)},${f5(to.lat)}" +
                "?overview=full&geometries=polyline6&annotations=duration"))
        } catch (e: Exception) {
            throw java.io.IOException("No route: ${first.message}; ${e.message}")
        }
    }

    fun parseValhalla(body: String): Route {
        val legs = JSONObject(body).getJSONObject("trip").getJSONArray("legs")
        val pts = ArrayList<LatLon>()
        val sec = ArrayList<Triple<Int, Int, Double>>()
        for (i in 0 until legs.length()) {
            val leg = legs.getJSONObject(i)
            val base = pts.size
            pts += Geo.decodePolyline(leg.getString("shape"))
            val man = leg.getJSONArray("maneuvers")
            for (j in 0 until man.length()) {
                val m = man.getJSONObject(j)
                sec += Triple(base + m.getInt("begin_shape_index"), base + m.getInt("end_shape_index"), m.getDouble("time"))
            }
        }
        return Route.build(pts, sec)
    }

    fun parseOsrm(body: String): Route {
        val r = JSONObject(body).getJSONArray("routes").getJSONObject(0)
        val pts = Geo.decodePolyline(r.getString("geometry"))
        val d = r.getJSONArray("legs").getJSONObject(0).getJSONObject("annotation").getJSONArray("duration")
        if (d.length() != pts.size - 1) return Route.build(pts, listOf(Triple(0, pts.size - 1, r.getDouble("duration"))))
        return Route.build(pts, (0 until d.length()).map { Triple(it, it + 1, d.getDouble(it)) })
    }

    /** Fills in posted limits from the map, a stretch at a time. A stretch that fails stays unknown. */
    fun loadLimits(route: Route, fromKm: Double = 0.0, progress: () -> Unit = {}): Int {
        var a = route.index(fromKm)
        var got = 0
        var misses = 0
        while (a < route.pts.size - 1) {
            var b = a + 1
            while (b < route.pts.size - 1 && route.cumKm[b + 1] - route.cumKm[a] < 120 && b - a < 8000) b++
            runCatching {
                val req = JSONObject()
                    .put("encoded_polyline", Geo.encodePolyline(route.pts.subList(a, b + 1)))
                    .put("shape_match", "walk_or_snap")
                    .put("costing", "auto")
                    .put("filters", JSONObject().put("action", "include").put("attributes",
                        JSONArray(listOf("edge.speed_limit", "edge.begin_shape_index", "edge.end_shape_index", "shape"))))
                got += applyLimits(route, a, Http.post("$VALHALLA/trace_attributes", req.toString(), "application/json"))
                misses = 0
            }.onFailure { misses++ }
            if (misses >= 2) break // the server is down or stalled; don't keep the plan waiting
            progress()
            a = b
            if (a < route.pts.size - 1) Thread.sleep(1200) // shared server: about one request a second
        }
        return got
    }

    fun applyLimits(route: Route, base: Int, body: String): Int {
        val o = JSONObject(body)
        val edges = o.getJSONArray("edges")
        // Indices point into the matched shape. That's our own points when the walk matched exactly;
        // if it had to snap, place each edge by position instead.
        val shape = o.str("shape").takeIf { it.isNotEmpty() }?.let { Geo.decodePolyline(it) }
        var n = 0
        var near = route.cumKm[base]
        for (i in 0 until edges.length()) {
            val e = edges.getJSONObject(i)
            val lim = e.optDouble("speed_limit", 0.0)
            var from = base + e.optInt("begin_shape_index")
            var to = base + e.optInt("end_shape_index")
            val s = shape?.getOrNull(e.optInt("begin_shape_index"))
            val t = shape?.getOrNull(e.optInt("end_shape_index"))
            val same = s == null || (from < route.pts.size && Geo.km(s, route.pts[from]) < 0.02)
            if (!same && s != null && t != null) {
                val ks = route.snap(s, near - 1, near + 30).km
                val kt = route.snap(t, ks, ks + 30).km
                from = route.index(ks)
                to = route.index(kt)
                near = ks
            }
            if (lim !in 5.0..160.0) continue
            for (k in from until to.coerceAtMost(route.pts.size - 1)) {
                route.limit[k] = lim
                n++
            }
        }
        return n
    }
}

/** Hourly forecasts at points along the route: Open-Meteo. */
object Forecast {
    private const val VARS = "temperature_2m,apparent_temperature,rain,showers,snowfall,snow_depth," +
        "weather_code,visibility,wind_speed_10m,wind_gusts_10m,is_day"

    fun load(route: Route, kms: List<Double>, days: Int): String {
        val p = kms.map { route.pointAt(it) }
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${p.joinToString(",") { f4(it.lat) }}" +
            "&longitude=${p.joinToString(",") { f4(it.lon) }}&hourly=$VARS&timeformat=unixtime&timezone=auto" +
            "&forecast_days=${days.coerceIn(1, 16)}"
        // One quick retry: this answers in under a second when it's well.
        return runCatching { String(Http.bytes(url, readMs = 10_000)) }.getOrElse {
            Thread.sleep(1500)
            String(Http.bytes(url, readMs = 15_000))
        }
    }

    fun parse(body: String, kms: List<Double>, names: List<String>): List<WxPoint> {
        val arr = if (body.trimStart().startsWith("[")) JSONArray(body) else JSONArray().put(JSONObject(body))
        return (0 until minOf(arr.length(), kms.size)).map { i ->
            val o = arr.getJSONObject(i)
            val h = o.getJSONObject("hourly")
            val t = h.getJSONArray("time")
            fun col(k: String) = h.optJSONArray(k)
            fun JSONArray?.d(j: Int, def: Double) = if (this == null || isNull(j)) def else getDouble(j)
            val code = col("weather_code")
            val temp = col("temperature_2m")
            val feels = col("apparent_temperature")
            val rain = col("rain")
            val shw = col("showers")
            val snow = col("snowfall")
            val depth = col("snow_depth")
            val vis = col("visibility")
            val wind = col("wind_speed_10m")
            val gust = col("wind_gusts_10m")
            val day = col("is_day")
            WxPoint(
                kms[i], names[i], o.optInt("utc_offset_seconds"),
                LongArray(t.length()) { t.getLong(it) },
                (0 until t.length()).map { j ->
                    if (temp == null || temp.isNull(j) || code == null || code.isNull(j)) null
                    else Wx(
                        code.getInt(j), temp.getDouble(j), feels.d(j, temp.getDouble(j)), snow.d(j, 0.0),
                        rain.d(j, 0.0) + shw.d(j, 0.0), depth.d(j, 0.0), vis.d(j, 20000.0),
                        wind.d(j, 0.0), gust.d(j, 0.0), day.d(j, 1.0) > 0.5,
                    )
                },
            )
        }
    }
}

/** Fuel, rest areas and town names beside the route: OpenStreetMap through Overpass. */
object Along {
    private val HOSTS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
    )

    class Found(val pois: List<Poi>, val towns: List<Town>)

    fun query(line: List<LatLon>): String {
        val pts = line.joinToString(",") { "${f4(it.lat)},${f4(it.lon)}" }
        // The box is only there to make the server's search quicker.
        val box = "${f4(line.minOf { it.lat } - .1)},${f4(line.minOf { it.lon } - .15)}," +
            "${f4(line.maxOf { it.lat } + .1)},${f4(line.maxOf { it.lon } + .15)}"
        return "[out:json][timeout:25][bbox:$box];(" +
            "nwr[amenity=fuel](around:2500,$pts);" +
            "nwr[highway~\"^(services|rest_area)$\"](around:1000,$pts);" +
            "node[place~\"^(city|town|village)$\"](around:8000,$pts););out center tags;"
    }

    /** Overpass can answer 200 with an error page, or with a partial list and a remark. */
    fun complete(body: String): Boolean {
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return false
        return o.has("elements") && !o.optString("remark").contains("error", true)
    }

    /**
     * Looks the route up in stretches of about 250 km. Returns raw answers, so parsing can be tested.
     * The public Overpass servers are often busy; one that fails is skipped for the rest of the
     * route, and Photon, which also knows gas stations and towns, covers what's left.
     */
    fun load(route: Route): List<String> {
        val out = ArrayList<String>()
        val hosts = HOSTS.toMutableList()
        var a = 0
        while (a < route.pts.size - 1) {
            var b = a + 1
            while (b < route.pts.size - 1 && route.cumKm[b + 1] - route.cumKm[a] < 250) b++
            val body = "data=" + enc(query(Geo.simplify(route.pts.subList(a, b + 1), 0.4)))
            var got: String? = null
            while (got == null && hosts.isNotEmpty()) {
                val h = hosts.first()
                got = try {
                    val r = String(Http.bytes(h, body.toByteArray(), "application/x-www-form-urlencoded", 15_000))
                    if (complete(r)) r else throw java.io.IOException("incomplete: ${r.takeLast(300)}")
                } catch (e: Exception) {
                    android.util.Log.w("RoadTrip", "$h: ${e.message}")
                    hosts.removeAt(0)
                    null
                }
            }
            out += got ?: viaPhoton(route, route.cumKm[a], route.cumKm[b])
            a = b
            if (a < route.pts.size - 1) Thread.sleep(1000)
        }
        return out
    }

    /** The same lookup through Photon: stations and towns around a point every 30 km. */
    private fun viaPhoton(route: Route, fromKm: Double, toKm: Double): String {
        val els = JSONArray()
        var km = fromKm
        while (km <= toKm) {
            val p = route.pointAt(km)
            els.addPhoton(Http.get("https://photon.komoot.io/reverse?lat=${f4(p.lat)}&lon=${f4(p.lon)}&radius=17&limit=40&lang=en" +
                "&osm_tag=amenity:fuel&osm_tag=highway:services&osm_tag=highway:rest_area" +
                "&osm_tag=place:city&osm_tag=place:town&osm_tag=place:village"))
            km += 30
            Thread.sleep(400)
        }
        return JSONObject().put("elements", els).toString()
    }

    internal fun JSONArray.addPhoton(body: String) {
        val a = JSONObject(body).getJSONArray("features")
        for (i in 0 until a.length()) {
            val f = a.getJSONObject(i)
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            val p = f.getJSONObject("properties")
            put(JSONObject().put("type", p.str("osm_type")).put("id", p.optLong("osm_id"))
                .put("lat", c.getDouble(1)).put("lon", c.getDouble(0))
                .put("tags", JSONObject().put(p.str("osm_key"), p.str("osm_value")).put("name", p.str("name"))))
        }
    }

    fun parse(bodies: List<String>, route: Route): Found {
        val pois = ArrayList<Poi>()
        val towns = ArrayList<Town>()
        val seen = HashSet<String>()
        for (body in bodies) {
            val els = JSONObject(body).getJSONArray("elements")
            for (i in 0 until els.length()) {
                val e = els.getJSONObject(i)
                if (!seen.add(e.optString("type") + e.optLong("id"))) continue
                val t = e.optJSONObject("tags") ?: continue
                val at = e.optJSONObject("center") ?: e
                val p = LatLon(at.optDouble("lat"), at.optDouble("lon"))
                if (p.lat.isNaN()) continue
                val place = t.str("place")
                if (place.isNotEmpty()) {
                    val name = t.str("name:en").ifEmpty { t.str("name") }
                    if (name.isEmpty()) continue
                    val s = route.snap(p)
                    if (s.offKm > 9) continue
                    towns += Town(s.km, s.offKm, name, listOf("city", "town", "village").indexOf(place))
                    continue
                }
                if (t.str("access") in listOf("private", "no") || t.str("disused") == "yes") continue
                val fuel = t.str("amenity") == "fuel"
                // Skip pumps that only sell diesel or are for trucks with a card-lock account.
                if (fuel && (t.str("hgv") == "only" || t.str("fuel:octane_87") == "no" ||
                        t.str("name").contains("cardlock", true) || t.str("name").contains("card lock", true))) continue
                val s = route.snap(p)
                if (s.offKm > 2.6) continue
                val name = t.str("brand").ifEmpty { t.str("name") }.ifEmpty { t.str("operator") }
                    .ifEmpty { if (fuel) "Gas station" else "Rest area" }
                pois += Poi(s.km, s.offKm, p.lat, p.lon, name, fuel, t.str("opening_hours") == "24/7")
            }
        }
        return Found(pois.sortedBy { it.km }, towns)
    }
}

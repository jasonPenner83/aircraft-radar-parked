package com.jason.roadtrip.net

import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Move
import com.jason.roadtrip.core.Poi
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.core.Town
import com.jason.roadtrip.core.Turn
import com.jason.roadtrip.core.Turns
import com.jason.roadtrip.core.Wx
import com.jason.roadtrip.core.WxPoint
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

data class Place(val name: String, val detail: String, val lat: Double, val lon: Double) {
    /** What the map says it is, such as fast_food. Empty for most. */
    var type = ""
}

internal fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
private fun f5(d: Double) = String.format(Locale.US, "%.5f", d)
private fun f4(d: Double) = String.format(Locale.US, "%.4f", d)
private fun JSONObject.str(k: String) = if (isNull(k)) "" else optString(k, "").trim()

/** Place search: Photon (OpenStreetMap data). */
object Search {
    fun find(q: String, near: LatLon?): List<Place> {
        val bias = near?.let { "&lat=${f5(it.lat)}&lon=${f5(it.lon)}&zoom=6&location_bias_scale=0.3" } ?: ""
        return parse(Http.get("https://photon.komoot.io/api/?limit=8&lang=en&q=${enc(q)}$bias"))
    }

    /** Somewhere to stop, near a place on the route. */
    class Near(val place: Place, val km: Double, val offKm: Double, val pump: String? = null, val addsMin: Double? = null) {
        fun offText() = when {
            addsMin == null -> if (offKm < .3) "Right by the route" else "${Turns.distance(offKm)} off the route"
            addsMin < 1 -> "Adds less than a minute"
            else -> "Adds about ${Math.round(addsMin)} min"
        } + if (pump != null) ", $pump next door" else ""

        /** The street and town, without the province and country. */
        fun where() = place.detail.split(", ").take(2).joinToString(", ")

        /** Gas next door is worth a small detour: it saves a separate stop. */
        val cost get() = (addsMin ?: (offKm * 2)) - if (pump != null) 4 else 0
    }

    /** A gas station close enough to call it one stop. */
    fun pumpBy(pois: List<Poi>, lat: Double, lon: Double) =
        pois.filter { it.fuel }.map { it to Geo.km(it.lat, it.lon, lat, lon) }.filter { it.second < .4 }.minByOrNull { it.second }?.first?.name

    private fun tags(k: StopKind) = when (k) {
        StopKind.FAST_FOOD -> listOf("amenity:fast_food")
        StopKind.RESTAURANT -> listOf("amenity:restaurant")
        StopKind.FUEL -> listOf("amenity:fuel")
        StopKind.NIGHT -> listOf("tourism:hotel", "tourism:motel")
        else -> listOf("highway:rest_area", "highway:services", "amenity:cafe")
    }

    /** Places of one kind around [km] along the route, the ones that cost the least time first. */
    fun near(route: Route, km: Double, kind: StopKind, pois: List<Poi> = emptyList()): List<Near> {
        val p = route.pointAt(km)
        val found = if (kind == StopKind.FUEL && pois.any { it.fuel && Math.abs(it.km - km) < 12 })
            pois.filter { it.fuel && Math.abs(it.km - km) < 12 }.map { Place(it.name, if (it.open24) "Open 24 h" else "", it.lat, it.lon) }
        else {
            val body = Http.get("https://photon.komoot.io/reverse?lat=${f5(p.lat)}&lon=${f5(p.lon)}&radius=9&limit=50&lang=en" +
                tags(kind).joinToString("") { "&osm_tag=$it" })
            parse(body)
        }
        val l = nearOf(found, route, km)
        if (l.isEmpty()) return l
        // Measured from well outside the town, so a stop on the way in or out counts for what it costs.
        val add = runCatching { Router.detours(route.pointAt(km - 8), l.map { LatLon(it.place.lat, it.place.lon) }, route.pointAt(km + 8)) }
            .onFailure { android.util.Log.w("RoadTrip", "detours: ${it.message} ${(it as? Http.Status)?.body?.take(200)}") }.getOrNull()
        return l.mapIndexed { i, n -> Near(n.place, n.km, n.offKm, if (kind == StopKind.FUEL) null else pumpBy(pois, n.place.lat, n.place.lon), add?.getOrNull(i)) }
            .sortedBy { it.cost }.take(8)
    }

    private fun plain(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).filter { it.isLetterOrDigit() }

    /** Only what really goes by the name asked for: "a and w" and "A&W" are the same, "West Avenue" isn't. */
    fun called(l: List<Place>, q: String): List<Place> {
        val want = plain(q.replace(" and ", " & ", true))
        if (want.isEmpty()) return emptyList()
        // A short name has to be words of its own, or A&W finds every law office and pet shop with paws.
        return if (want.length > 3) l.filter { plain(it.name.replace(" and ", " & ", true)).contains(want) }
        else l.filter { p ->
            val t = p.name.replace(" and ", " & ", true).split(Regex("[^\\p{L}\\p{N}]+")).map(::plain).filter { it.isNotEmpty() }
            t.indices.any { i -> (i..t.size).any { j -> t.subList(i, j).joinToString("") == want } }
        }
    }

    /**
     * Places by name around [km] along the route, such as every A&W in a city, the one that costs the least time first.
     * [from] is where the truck is: nothing behind it counts.
     */
    fun named(route: Route, km: Double, q: String, from: Double = 0.0, pois: List<Poi> = emptyList()): List<Near> {
        val p = route.pointAt(km)
        val up = .14
        val side = up / Math.cos(Math.toRadians(p.lat))
        val box = "${f4(p.lon - side)},${f4(p.lat - up)},${f4(p.lon + side)},${f4(p.lat + up)}"
        val first = runCatching {
            called(parse(Http.get("https://photon.komoot.io/api/?limit=50&lang=en&q=${enc(q.trim())}&lat=${f5(p.lat)}&lon=${f5(p.lon)}&bbox=$box")), q)
        }
        // Photon can trip over names like A&W. Overpass looks at the name as it's written.
        val found = first.getOrNull()?.takeIf { it.isNotEmpty() } ?: runCatching { called(Along.named(p, q), q) }.getOrElse { throw first.exceptionOrNull() ?: it }
        val l = nearOf(found, route, km).filter { it.km > from + 1 }.take(25)
        if (l.isEmpty()) return l
        val a = maxOf(from, minOf(km, l.minOf { it.km }) - 4)
        val b = minOf(route.totalKm, maxOf(km, l.maxOf { it.km }) + 4)
        val add = runCatching { Router.detours(route.pointAt(a), l.map { LatLon(it.place.lat, it.place.lon) }, route.pointAt(b)) }
            .onFailure { android.util.Log.w("RoadTrip", "detours: ${it.message}") }.getOrNull()
        return l.mapIndexed { i, n -> Near(n.place, n.km, n.offKm, pumpBy(pois, n.place.lat, n.place.lon), add?.getOrNull(i)) }.sortedBy { it.cost }.take(8)
    }

    /** What kind of stop a found place makes. */
    fun kindOf(p: Place) = when (p.type) {
        "fast_food", "food_court", "ice_cream" -> StopKind.FAST_FOOD
        "restaurant", "pub", "bar" -> StopKind.RESTAURANT
        "fuel" -> StopKind.FUEL
        "hotel", "motel", "guest_house", "hostel" -> StopKind.NIGHT
        else -> StopKind.BREAK
    }

    fun nearOf(l: List<Place>, route: Route, km: Double): List<Near> = l.map {
        val s = route.snap(LatLon(it.lat, it.lon), km - 25, km + 25)
        Near(it, s.km, s.offKm)
    }.filter { it.offKm < 7 }.distinctBy { if (it.place.detail.any { c -> c.isDigit() }) it.place.name + it.place.detail else "${it.place.lat} ${it.place.lon}" }.sortedBy { it.offKm }.take(40)

    /** What's at a spot pressed on the map. From far out ([town]), that means the nearest town. */
    fun at(p: LatLon, town: Boolean): Place {
        val l = runCatching {
            parse(Http.get("https://photon.komoot.io/reverse?lat=${f5(p.lat)}&lon=${f5(p.lon)}&limit=1&lang=en" + if (town) "&radius=30&layer=city" else ""))
        }.getOrDefault(emptyList())
        val f = l.firstOrNull() ?: return Place("Dropped pin", "", p.lat, p.lon)
        return if (town) f else Place(f.name, f.detail, p.lat, p.lon)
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
            Place(name, detail, c.getDouble(1), c.getDouble(0)).also { it.type = p.str("osm_value") }
        }.distinctBy { it.name + it.detail }
    }
}

/** Routes and speed limits: Valhalla on FOSSGIS's public server, with FOSSGIS's OSRM as the fallback. */
object Router {
    private const val VALHALLA = "https://valhalla1.openstreetmap.de"

    /** Drives through [pts] in order. */
    fun route(pts: List<LatLon>, heading: Double = Double.NaN): Route {
        val locs = JSONArray()
        pts.forEachIndexed { i, p ->
            val o = JSONObject().put("lat", p.lat).put("lon", p.lon)
            // Points in between don't split the trip. The radius lets the router pick the right side of
            // a divided highway; without it, a point on the wrong side means a long loop back.
            if (i == 0 && !heading.isNaN()) o.put("heading", heading.toInt())
            if (i in 1 until pts.size - 1) o.put("type", "via").put("radius", 60)
            locs.put(o)
        }
        val req = JSONObject()
            .put("costing", "auto")
            .put("units", "kilometers")
            .put("directions_type", "instructions")
            .put("locations", locs)
        val first = try {
            return parseValhalla(Http.post("$VALHALLA/route", req.toString(), "application/json"))
        } catch (e: Exception) {
            e
        }
        try {
            // Valhalla refuses very long routes; OSRM doesn't.
            return parseOsrm(Http.get("https://routing.openstreetmap.de/routed-car/route/v1/driving/" +
                pts.joinToString(";") { "${f5(it.lon)},${f5(it.lat)}" } +
                "?overview=full&geometries=polyline6&annotations=duration&steps=true"))
        } catch (e: Exception) {
            throw java.io.IOException("No route: ${first.message}; ${e.message}")
        }
    }

    /** Different ways from [a] to [b], the router's favourite first. Often there's only one on a long drive. */
    fun ways(a: LatLon, b: LatLon): List<Route> {
        fun ask(more: JSONObject) = Http.post("$VALHALLA/route", more.put("costing", "auto").put("units", "kilometers")
            .put("directions_type", "instructions")
            .put("locations", JSONArray(listOf(a, b).map { JSONObject().put("lat", it.lat).put("lon", it.lon) })).toString(), "application/json")
        val l = runCatching { parseWays(ask(JSONObject().put("alternates", 3))) }.getOrDefault(emptyList())
        if (l.isNotEmpty()) return l
        return try {
            parseOsrmWays(Http.get("https://routing.openstreetmap.de/routed-car/route/v1/driving/" +
                "${f5(a.lon)},${f5(a.lat)};${f5(b.lon)},${f5(b.lat)}?overview=full&geometries=polyline6&annotations=duration&steps=true&alternatives=3"))
        } catch (e: Exception) {
            throw java.io.IOException("The route service isn't answering. Try again in a minute.")
        }
    }

    fun parseWays(body: String): List<Route> {
        val o = JSONObject(body)
        val more = o.optJSONArray("alternates") ?: JSONArray()
        return listOf(parseTrip(o.getJSONObject("trip"))) + (0 until more.length()).map { parseTrip(more.getJSONObject(it).getJSONObject("trip")) }
    }

    fun parseOsrmWays(body: String): List<Route> = JSONObject(body).getJSONArray("routes").let { a -> (0 until a.length()).map { parseOsrm(a.getJSONObject(it)) } }

    /**
     * The nearest road of at least [least] importance to a spot tapped on the map. From far out a finger
     * covers kilometres, and without this the route would run off to some farm road.
     */
    fun roadNear(p: LatLon, least: String): LatLon? = parseRoad(Http.post("$VALHALLA/locate", JSONObject().put("costing", "auto")
        .put("locations", JSONArray().put(JSONObject().put("lat", p.lat).put("lon", p.lon)
            .put("search_filter", JSONObject().put("min_road_class", least)))).toString(), "application/json"))

    fun parseRoad(body: String): LatLon? {
        val e = JSONArray(body).getJSONObject(0).optJSONArray("edges") ?: return null
        return e.optJSONObject(0)?.let { LatLon(it.getDouble("correlated_lat"), it.getDouble("correlated_lon")) }
    }

    /**
     * What the road at [p] is called, name first and then its number. [heading] keeps it off the road that crosses
     * overhead, but it's only a hint: when nothing fits it, the nearest road counts.
     */
    fun roadName(p: LatLon, heading: Double): String? =
        (if (heading.isNaN()) null else parseRoadName(roadsAt(p, heading))) ?: parseRoadName(roadsAt(p, Double.NaN))

    fun roadsAt(p: LatLon, heading: Double): String = Http.post("$VALHALLA/locate", JSONObject().put("costing", "auto").put("verbose", true)
        .put("locations", JSONArray().put(JSONObject().put("lat", p.lat).put("lon", p.lon).put("radius", 25)
            // Lanes and parking lots have no names, and they'd win when they're a metre closer.
            .put("search_filter", JSONObject().put("min_road_class", "residential"))
            .apply { if (!heading.isNaN()) put("heading", heading.toInt()).put("heading_tolerance", 45) })).toString(), "application/json")

    fun parseRoadName(body: String): String? {
        val l = JSONArray(body).getJSONObject(0).optJSONArray("edges") ?: return null
        return (0 until l.length()).map { l.getJSONObject(it) }.sortedBy { it.optDouble("distance", 0.0) }.firstNotNullOfOrNull { e ->
            val n = e.optJSONObject("edge_info")?.optJSONArray("names")
            (0 until (n?.length() ?: 0)).map { n!!.getString(it) }.filter { it.isNotBlank() }.distinct().take(2).joinToString(" · ").ifEmpty { null }
        }
    }

    fun parseValhalla(body: String): Route = parseTrip(JSONObject(body).getJSONObject("trip"))

    private fun parseTrip(trip: JSONObject): Route {
        val legs = trip.getJSONArray("legs")
        val pts = ArrayList<LatLon>()
        val sec = ArrayList<Triple<Int, Int, Double>>()
        val steps = ArrayList<Triple<Int, JSONObject, Boolean>>()
        for (i in 0 until legs.length()) {
            val leg = legs.getJSONObject(i)
            val base = pts.size
            pts += Geo.decodePolyline(leg.getString("shape"))
            val man = leg.getJSONArray("maneuvers")
            for (j in 0 until man.length()) {
                val m = man.getJSONObject(j)
                steps += Triple(base + m.getInt("begin_shape_index"), m, i == legs.length() - 1)
                sec += Triple(base + m.getInt("begin_shape_index"), base + m.getInt("end_shape_index"), m.getDouble("time"))
            }
        }
        val r = Route.build(pts, sec)
        // Every point the route goes through ends a leg with an "arrive"; only the last one is real.
        r.turns = steps.mapNotNull { (at, m, last) -> Turns.valhalla(m, r.cumKm[at])?.takeIf { last || it.move != Move.ARRIVE } }
        return r
    }

    fun parseOsrm(body: String): Route = parseOsrm(JSONObject(body).getJSONArray("routes").getJSONObject(0))

    private fun parseOsrm(r: JSONObject): Route {
        val pts = Geo.decodePolyline(r.getString("geometry"))
        val legs = r.getJSONArray("legs")
        fun turns(route: Route) = route.apply {
            val steps = (0 until legs.length()).flatMap { l ->
                val a = legs.getJSONObject(l).optJSONArray("steps") ?: JSONArray()
                (0 until a.length()).map { a.getJSONObject(it) to (l == legs.length() - 1) }
            }
            val all = steps.sumOf { it.first.optDouble("distance", 0.0) }.coerceAtLeast(1.0)
            var done = 0.0
            turns = steps.mapNotNull { (s, last) ->
                val km = done / all * totalKm
                done += s.optDouble("distance", 0.0)
                Turns.osrm(s, km)?.takeIf { last || it.move != Move.ARRIVE }
            }
        }
        val d = (0 until legs.length()).flatMap { l ->
            val a = legs.getJSONObject(l).getJSONObject("annotation").getJSONArray("duration")
            (0 until a.length()).map { a.getDouble(it) }
        }
        if (d.size != pts.size - 1) return turns(Route.build(pts, listOf(Triple(0, pts.size - 1, r.getDouble("duration")))))
        return turns(Route.build(pts, d.mapIndexed { i, t -> Triple(i, i + 1, t) }))
    }

    /** Minutes each place adds to driving from [a] to [b]. Null where it can't be reached. */
    fun detours(a: LatLon, l: List<LatLon>, b: LatLon): List<Double?> {
        fun at(p: LatLon) = JSONObject().put("lat", p.lat).put("lon", p.lon)
        // Two short lists rather than everywhere-to-everywhere, which the shared server refuses.
        fun ask(from: List<LatLon>, to: List<LatLon>) = Http.post("$VALHALLA/sources_to_targets", JSONObject()
            .put("sources", JSONArray(from.map(::at))).put("targets", JSONArray(to.map(::at))).put("costing", "auto").toString(), "application/json")
        val into = ask(listOf(a), l + b)
        Thread.sleep(1000)
        return parseDetours(into, ask(l, listOf(b)), l.size)
    }

    fun parseDetours(into: String, out: String, n: Int): List<Double?> {
        fun t(o: JSONArray, i: Int, j: Int) = o.getJSONArray(i).getJSONObject(j).let { if (it.isNull("time")) null else it.getDouble("time") }
        val x = JSONObject(into).getJSONArray("sources_to_targets")
        val y = JSONObject(out).getJSONArray("sources_to_targets")
        val straight = t(x, 0, n) ?: throw java.io.IOException("no way through")
        return (0 until n).map { i ->
            val a = t(x, 0, i)
            val b = t(y, i, 0)
            if (a == null || b == null) null else ((a + b - straight) / 60).coerceAtLeast(0.0)
        }
    }

    /** Fills in posted limits from the map, a stretch at a time. A stretch that fails stays open for [limitsAhead]. */
    fun loadLimits(route: Route, fromKm: Double = 0.0, progress: () -> Unit = {}): Int {
        var km = fromKm
        var got = 0
        var misses = 0
        while (true) {
            val part = route.unasked(km) ?: break
            runCatching {
                got += limits(route, part)
                misses = 0
            }.onFailure { misses++ }
            if (misses >= 2) break // the server is down or stalled; don't keep the plan waiting
            progress()
            km = route.cumKm[part.last]
            if (route.unasked(km) != null) Thread.sleep(1200) // shared server: about one request a second
        }
        return got
    }

    /** The limits for one stretch. */
    fun limits(route: Route, part: IntRange): Int {
        val req = JSONObject()
            .put("encoded_polyline", Geo.encodePolyline(route.pts.subList(part.first, part.last + 1)))
            .put("shape_match", "walk_or_snap")
            .put("costing", "auto")
            .put("filters", JSONObject().put("action", "include").put("attributes",
                JSONArray(listOf("edge.speed_limit", "edge.begin_shape_index", "edge.end_shape_index", "shape"))))
        val n = applyLimits(route, part.first, Http.post("$VALHALLA/trace_attributes", req.toString(), "application/json"))
        route.asked.fill(true, part.first, part.last)
        return n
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
                o.str("timezone"),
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

    private fun pattern(q: String) = q.trim().split(Regex("\\s+(?:and|&)\\s+|\\s*&\\s*|[\\s\"'’\\\\]+")).filter { it.isNotEmpty() }
        .map { Regex("[^\\p{L}\\p{N}]").replace(it, ".") }.let { l ->
            val s = l.joinToString("[^a-z0-9]{0,3}(and)?[^a-z0-9]{0,3}")
            if (l.sumOf { it.length } > 3) s else "(^|[^a-z0-9])$s([^a-z0-9]|$)"
        }

    /** Everything around [p] with [q] in its name, whichever way "and" is written. */
    fun named(p: LatLon, q: String): List<Place> {
        val body = "data=" + enc("[out:json][timeout:15];nwr[name~\"${pattern(q)}\",i][!highway][!place](around:15000,${f4(p.lat)},${f4(p.lon)});out center tags 60;")
        var last: Throwable? = null
        for (h in HOSTS) runCatching {
            val r = String(Http.bytes(h, body.toByteArray(), "application/x-www-form-urlencoded", 15_000))
            if (!complete(r)) throw java.io.IOException("incomplete")
            return places(r)
        }.onFailure { last = it }
        throw last!!
    }

    /**
     * Places along parts of the route, by name, or by kind when there are [tags]. Overpass knows the most but is often busy,
     * and Photon is quick but trips over some names, so a name is looked up in both.
     */
    fun ahead(route: Route, parts: List<Pair<Double, Double>>, name: String, tags: List<String>): List<Place> {
        val lines = parts.map { (a, b) -> Geo.simplify(listOf(route.pointAt(a)) + route.pts.filterIndexed { i, _ -> route.cumKm[i] > a && route.cumKm[i] < b } + route.pointAt(b), .8) }
        val job = java.util.concurrent.FutureTask { overpass(aheadQuery(lines, name, tags)) }
        Thread(job).start()
        val quick = if (tags.isNotEmpty()) null else runCatching { photonAhead(route, parts, name) }
        val full = runCatching { job.get().let { places(it) } }
        if (tags.isNotEmpty()) return full.getOrElse { photonKinds(route, parts, tags) }.filter { it.name.isNotEmpty() }
        if (quick!!.isFailure && full.isFailure) throw full.exceptionOrNull()!!
        return Search.called(full.getOrDefault(emptyList()) + quick.getOrDefault(emptyList()), name)
    }

    fun aheadQuery(lines: List<List<LatLon>>, name: String, tags: List<String>): String {
        val all = lines.flatten()
        val box = "${f4(all.minOf { it.lat } - .15)},${f4(all.minOf { it.lon } - .25)},${f4(all.maxOf { it.lat } + .15)},${f4(all.maxOf { it.lon } + .25)}"
        val sel = if (tags.isNotEmpty()) listOf("[amenity~\"^(${tags.joinToString("|")})$\"][name]" to 5000)
            else listOf("amenity", "shop", "tourism", "leisure").map { "[$it][name~\"${pattern(name)}\",i]" to 12000 }
        return "[out:json][timeout:20][bbox:$box];(" + lines.joinToString("") { l ->
            val pts = l.joinToString(",") { "${f4(it.lat)},${f4(it.lon)}" }
            sel.joinToString("") { (s, r) -> "nwr$s(around:$r,$pts);" }
        } + ");out center tags 600;"
    }

    private fun overpass(q: String): String {
        val body = "data=" + enc(q)
        var last: Throwable? = null
        for (h in HOSTS) runCatching {
            val r = String(Http.bytes(h, body.toByteArray(), "application/x-www-form-urlencoded", 15_000, 18_000))
            if (!complete(r)) throw java.io.IOException("incomplete")
            return r
        }.onFailure { last = it }
        throw last!!
    }

    private fun photonAhead(route: Route, parts: List<Pair<Double, Double>>, name: String): List<Place> {
        val out = ArrayList<Place>()
        for ((a, b) in parts) {
            var km = a
            while (km < b) {
                val to = minOf(b, km + 150)
                val l = (0..15).map { route.pointAt(km + (to - km) * it / 15) }
                val box = "${f4(l.minOf { it.lon } - .15)},${f4(l.minOf { it.lat } - .1)},${f4(l.maxOf { it.lon } + .15)},${f4(l.maxOf { it.lat } + .1)}"
                val mid = l[7]
                out += Search.parse(Http.get("https://photon.komoot.io/api/?limit=50&lang=en&q=${enc(name)}&lat=${f4(mid.lat)}&lon=${f4(mid.lon)}&bbox=$box"))
                km = to
                Thread.sleep(300)
            }
        }
        return out
    }

    private fun photonKinds(route: Route, parts: List<Pair<Double, Double>>, tags: List<String>): List<Place> {
        val out = ArrayList<Place>()
        for ((a, b) in parts) {
            var km = a + 10
            while (km < b) {
                val p = route.pointAt(km)
                out += Search.parse(Http.get("https://photon.komoot.io/reverse?lat=${f4(p.lat)}&lon=${f4(p.lon)}&radius=16&limit=50&lang=en" + tags.joinToString("") { "&osm_tag=amenity:$it" }))
                km += 28
                Thread.sleep(300)
            }
        }
        return out
    }

    internal fun places(body: String): List<Place> {
        val a = JSONObject(body).getJSONArray("elements")
        return (0 until a.length()).mapNotNull { i ->
            val e = a.getJSONObject(i)
            val t = e.optJSONObject("tags") ?: return@mapNotNull null
            val at = e.optJSONObject("center") ?: e
            if (at.isNull("lat")) return@mapNotNull null
            val street = listOf(t.str("addr:housenumber"), t.str("addr:street")).filter { it.isNotEmpty() }.joinToString(" ")
            Place(t.str("name"), listOf(street, t.str("addr:city")).filter { it.isNotEmpty() }.joinToString(", "), at.getDouble("lat"), at.getDouble("lon"))
                .also { it.type = t.str("amenity").ifEmpty { t.str("tourism") }.ifEmpty { t.str("shop") } }
        }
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

/** The province or state around [at], its time zone, and how high the ground is there. */
class Region(val at: LatLon, val name: String, val country: String, val zone: java.time.ZoneId?, val ground: Double) {
    companion object {
        /** Keeps what [last] knew when only one of the two services answers. */
        fun at(p: LatLon, last: Region?): Region? {
            val place = runCatching { place(Http.get("https://photon.komoot.io/reverse?lat=${f4(p.lat)}&lon=${f4(p.lon)}&radius=40&limit=1&lang=en")) }.getOrNull()
            val sky = runCatching { sky(Http.get("https://api.open-meteo.com/v1/forecast?latitude=${f4(p.lat)}&longitude=${f4(p.lon)}&current=temperature_2m&timezone=auto")) }.getOrNull()
            if (place == null) return last?.let { l -> sky?.let { Region(l.at, l.name, l.country, it.first, it.second) } }
                ?: sky?.let { Region(p, "", "", it.first, it.second) }
            return Region(p, place.first, place.second, sky?.first ?: last?.zone, sky?.second ?: Double.NaN)
        }

        internal fun place(body: String): Pair<String, String>? =
            JSONObject(body).getJSONArray("features").optJSONObject(0)?.getJSONObject("properties")?.let { it.str("state") to it.str("country") }

        internal fun sky(body: String): Pair<java.time.ZoneId?, Double> = JSONObject(body).let { o ->
            runCatching { java.time.ZoneId.of(o.getString("timezone")) }.getOrNull() to o.optDouble("elevation")
        }
    }
}

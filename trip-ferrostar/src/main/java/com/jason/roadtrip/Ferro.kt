package com.jason.roadtrip

import android.content.Context
import android.location.Location
import android.util.Log
import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Move
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Turns
import com.jason.roadtrip.net.Http
import com.jason.roadtrip.net.Router
import org.json.JSONArray
import org.json.JSONObject
import uniffi.ferrostar.CourseFiltering
import uniffi.ferrostar.CourseOverGround
import uniffi.ferrostar.DeviationCalculationPolicy
import uniffi.ferrostar.DeviationKind
import uniffi.ferrostar.GeographicCoordinate
import uniffi.ferrostar.LaneInfo
import uniffi.ferrostar.NavState
import uniffi.ferrostar.NavigationControllerConfig
import uniffi.ferrostar.Navigator
import uniffi.ferrostar.RouteDeviation
import uniffi.ferrostar.RouteDeviationTracking
import uniffi.ferrostar.RouteStep
import uniffi.ferrostar.Speed
import uniffi.ferrostar.TripState
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.Uuid
import uniffi.ferrostar.WaypointAdvanceMode
import uniffi.ferrostar.createNavigator
import uniffi.ferrostar.createOsrmResponseParser
import uniffi.ferrostar.stepAdvanceDistanceEntryAndExit
import uniffi.ferrostar.stepAdvanceDistanceFromStep
import uniffi.ferrostar.stepAdvanceDistanceToEndOfStep
import uniffi.ferrostar.stepAdvanceOr
import java.time.Instant

/**
 * Ferrostar following the route: where the truck is on it, when it has left it, which step it's on and
 * when to speak. Road Trip's map, weather, stops and planner are the same as ever. Anything Ferrostar
 * can't do (an older saved trip, the backup route service) falls back to Road Trip's own directions.
 */
object Ferro {
    private const val TAG = "Ferro"
    private const val VALHALLA = "https://valhalla1.openstreetmap.de/route"
    /** Steps handed over at a time. Every fix copies all of them in and out, so the whole trip would be wasteful. */
    private const val WINDOW = 12

    var on = true; private set
    private var prefs: android.content.SharedPreferences? = null

    fun init(c: Context) {
        prefs = c.getSharedPreferences("ferro", Context.MODE_PRIVATE)
        on = prefs!!.getBoolean("on", true)
        TripEngine.router = ::route
    }

    /** Whose directions this trip gets, for the button on the phone. */
    val label get() = if (!on) "Road Trip's own" else {
        val r = TripEngine.trip?.route
        if (r != null && (r.raw == null || broken === r)) "Ferrostar can't on this trip" else "Ferrostar"
    }

    fun use(ferrostar: Boolean) {
        on = ferrostar
        prefs?.edit()?.putBoolean("on", ferrostar)?.apply()
        forget()
    }

    // ---- routes ----

    fun route(pts: List<LatLon>, heading: Double): Route = try {
        parse(Http.post(VALHALLA, request(pts, heading).toString(), "application/json"))
    } catch (e: Exception) {
        Log.w(TAG, "no Ferrostar route: ${e.message}")
        Router.route(pts, heading)
    }

    internal fun request(pts: List<LatLon>, heading: Double): JSONObject {
        val locs = JSONArray()
        pts.forEachIndexed { i, p ->
            val o = JSONObject().put("lat", p.lat).put("lon", p.lon)
            if (i == 0 && !heading.isNaN()) o.put("heading", heading.toInt())
            if (i in 1 until pts.size - 1) o.put("type", "via").put("radius", 60)
            locs.put(o)
        }
        return JSONObject().put("format", "osrm").put("costing", "auto").put("units", "kilometers")
            .put("banner_instructions", true).put("voice_instructions", true)
            .put("filters", JSONObject().put("action", "include").put("attributes", JSONArray(listOf(
                "shape_attributes.speed_limit", "shape_attributes.time", "shape_attributes.length"))))
            .put("locations", locs)
    }

    /** Reads one answer twice: as Road Trip's own route, and kept as it is for Ferrostar. */
    fun parse(body: String): Route {
        val o = JSONObject(body)
        val route = o.getJSONArray("routes").getJSONObject(0)
        val legs = route.getJSONArray("legs").list()
        val pts = Geo.decodePolyline(route.getString("geometry"))
        fun marks(k: String) = legs.flatMap { l -> l.getJSONObject("annotation").getJSONArray(k).let { a -> (0 until a.length()).map { a.get(it) } } }
        val sec = marks("duration").map { (it as Number).toDouble() }
        require(sec.size == pts.size - 1) { "times don't match the route" }
        val steps = legs.flatMap { it.getJSONArray("steps").list() }
        val starts = starts(steps.map { Geo.decodePolyline(it.getString("geometry")).size }, pts.size)
        // The times along the road leave out waiting at turns and lights; the steps' own times have it.
        val each = steps.indices.flatMap { i ->
            val part = sec.subList(starts[i], starts.getOrElse(i + 1) { pts.size - 1 })
            val more = steps[i].getDouble("duration") / part.sum().coerceAtLeast(.001)
            part.map { it * more }
        }
        val r = Route.build(pts, each.mapIndexed { i, s -> Triple(i, i + 1, s) })
        // The posted limits come with the route here, instead of from a second round of requests.
        marks("maxspeed").forEachIndexed { i, m ->
            (m as? JSONObject)?.optDouble("speed")?.takeIf { it in 5.0..160.0 }?.let { r.limit[i] = if (m.optString("unit") == "mph") it * 1.609344 else it }
        }
        r.turns = steps.mapIndexedNotNull { i, s ->
            val t = Turns.osrm(s, r.cumKm[starts[i]]) ?: return@mapIndexedNotNull null
            if (t.move == Move.ARRIVE) return@mapIndexedNotNull t.takeIf { i == steps.size - 1 }
            val text = Turns.tidy(s.getJSONObject("maneuver").optString("instruction").trim().trimEnd('.')).ifEmpty { t.text }
            // The words for a turn are the last thing said on the step before it.
            val say = steps.getOrNull(i - 1)?.optJSONArray("voiceInstructions")?.list()?.lastOrNull()?.optString("announcement")?.trim()?.trimEnd('.')
            t.copy(text = text, road = s.optString("name"), say = Turns.aloud(say ?: text))
        }
        slim(route)
        r.raw = o.toString()
        return r
    }

    /** Drops what Ferrostar doesn't use, because the rest is saved with the trip. */
    private fun slim(route: JSONObject) {
        for (l in route.getJSONArray("legs").list()) {
            l.remove("annotation")
            l.remove("admins")
            for (s in l.getJSONArray("steps").list()) s.put("intersections", JSONArray())
        }
    }

    private fun JSONArray.list() = (0 until length()).map { getJSONObject(it) }

    /** Where each step begins among the route's points: steps share the point where they meet. */
    private fun starts(sizes: List<Int>, points: Int): IntArray {
        var at = 0
        return IntArray(sizes.size) { i -> at.coerceAtMost(points - 1).also { at += sizes[i] - 1 } }
    }

    // ---- following ----

    /** What Ferrostar makes of one fix. [say] is set once for each thing to speak. */
    class Fix(val km: Double, val offKm: Double, val off: Boolean, val say: String?)

    /** Everything about one route: its steps as Ferrostar sees them, and where they are in Road Trip's. */
    private class Plan(val route: Route, val whole: uniffi.ferrostar.Route) {
        val steps: List<RouteStep> = whole.steps
        val from = starts(steps.map { it.geometry.size }, route.pts.size).let { s -> DoubleArray(s.size) { route.cumKm[s[it]] } }
        fun to(i: Int) = from.getOrElse(i + 1) { route.totalKm }
        fun at(km: Double) = from.indexOfLast { it <= km }.coerceIn(0, steps.size - 1)
        var end = 0
        var nav: Navigator? = null
        var state: NavState? = null
        /** Never the same thing twice: a wobbly GPS can put the truck back before the point where it was said. */
        val said = HashSet<Uuid>()
        var lanes: List<LaneInfo> = emptyList()
    }

    private var plan: Plan? = null
    private var broken: Route? = null

    private fun forget() {
        plan?.nav?.let { (it as? AutoCloseable)?.close() }
        plan = null
        broken = null
    }

    private fun planFor(r: Route): Plan? {
        plan?.let { if (it.route === r) return it }
        val raw = r.raw ?: return null
        if (broken === r) return null
        forget()
        val p = createOsrmResponseParser(6u).parseResponse(raw.toByteArray()).first()
        return Plan(r, p).also { plan = it }
    }

    private fun config() = NavigationControllerConfig(
        waypointAdvance = WaypointAdvanceMode.WaypointWithinRange(100.0),
        // Through the turn and out the other side. The second rule catches a turn cut so wide, or passed
        // in such a gap between fixes, that the first never saw it.
        stepAdvanceCondition = stepAdvanceOr(listOf(
            stepAdvanceDistanceEntryAndExit(30u, 5u, 32u),
            stepAdvanceDistanceFromStep(60u, 32u, DeviationCalculationPolicy.WHILE_ON_ROUTE),
        )),
        arrivalStepAdvanceCondition = stepAdvanceDistanceToEndOfStep(30u, 32u),
        routeDeviationTracking = RouteDeviationTracking.StaticThreshold(32u, 50.0),
        snappedLocationCourseFiltering = CourseFiltering.RAW,
    )

    /** Hands Ferrostar the steps from [i] on, and starts it there. */
    private fun Plan.begin(i: Int, u: UserLocation) {
        (nav as? AutoCloseable)?.close()
        end = minOf(i + WINDOW, steps.size)
        nav = createNavigator(whole.copy(steps = steps.subList(i, end)), config(), false)
        state = nav!!.getInitialState(u)
    }

    /** One fix. Null means Ferrostar isn't following this route, and Road Trip's own directions should. */
    fun follow(r: Route, loc: Location, km: Double): Fix? {
        if (!on) return null
        return try {
            planFor(r)?.fix(user(loc), LatLon(loc.latitude, loc.longitude), km)
        } catch (e: Throwable) {
            // Directions that stop half way would be worse than the old ones.
            Log.e(TAG, "gave up on this route", e)
            forget()
            broken = r
            null
        }
    }

    private fun user(l: Location) = UserLocation(
        GeographicCoordinate(l.latitude, l.longitude), if (l.hasAccuracy()) l.accuracy.toDouble() else 10.0,
        if (l.hasBearing()) CourseOverGround(l.bearing.toInt().mod(360).toUShort(), null) else null,
        Instant.now(), if (l.hasSpeed()) Speed(l.speed.toDouble(), null) else null,
    )

    private fun Plan.fix(u: UserLocation, p: LatLon, km: Double): Fix {
        if (nav == null) begin(at(km), u) else state = nav!!.updateUserLocation(u, state!!)
        (state!!.tripState as? TripState.Navigating)?.let {
            // A few steps left of the ones it has: time for more.
            if (end < steps.size && it.remainingSteps.size <= 4) begin(end - it.remainingSteps.size, u)
        }
        val t = state!!.tripState as? TripState.Navigating ?: return Fix(route.totalKm, 0.0, false, null).also { lanes = emptyList() }
        val away = ((t.deviation as? RouteDeviation.Deviation)?.kind as? DeviationKind.CompletelyOffRoute)?.deviationFromRouteLine
        if (away != null) {
            lanes = emptyList()
            // Back on the route further along than the steps Ferrostar has, or it lost its place.
            val s = route.snap(p, km, km + 60)
            if (s.offKm < .03) begin(at(s.km), u)
            return Fix(if (s.offKm < .3) s.km else km, s.offKm, s.offKm >= .03, null)
        }
        val i = end - t.remainingSteps.size
        val len = steps[i].geometry.zipWithNext { a, b -> Geo.km(a.lat, a.lng, b.lat, b.lng) }.sum()
        val gone = if (len <= 0) 1.0 else (1 - t.progress.distanceToNextManeuver / 1000 / len).coerceIn(0.0, 1.0)
        lanes = t.visualInstruction?.subContent?.laneInfo ?: emptyList()
        val s = t.spokenInstruction?.takeIf { said.add(it.utteranceId) }
        return Fix(from[i] + gone * (to(i) - from[i]), 0.0, false, s?.let { Turns.aloud(it.text) })
    }

    /** The lanes at the next turn and whether each one goes the right way; empty when the map doesn't say. */
    fun lanes(): List<Pair<Move, Boolean>> {
        val l = plan?.takeIf { on && it.route === TripEngine.trip?.route }?.lanes ?: return emptyList()
        return l.map { move(it.activeDirection ?: it.directions.firstOrNull() ?: "") to it.active }
    }

    private fun move(s: String) = when (s) {
        "left" -> Move.LEFT
        "right" -> Move.RIGHT
        "slight left" -> Move.SLIGHT_LEFT
        "slight right" -> Move.SLIGHT_RIGHT
        "sharp left" -> Move.SHARP_LEFT
        "sharp right" -> Move.SHARP_RIGHT
        "uturn" -> Move.UTURN
        else -> Move.STRAIGHT
    }
}

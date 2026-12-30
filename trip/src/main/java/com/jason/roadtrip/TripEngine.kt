package com.jason.roadtrip

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.Itinerary
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Carry
import com.jason.roadtrip.core.Move
import com.jason.roadtrip.core.Own
import com.jason.roadtrip.core.RoadReport
import com.jason.roadtrip.core.Pace
import com.jason.roadtrip.core.Planner
import com.jason.roadtrip.core.Poi
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.core.Skip
import com.jason.roadtrip.core.Stop
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.core.Turn
import com.jason.roadtrip.core.Turns
import com.jason.roadtrip.core.Town
import com.jason.roadtrip.core.WxPoint
import com.jason.roadtrip.core.Zones
import com.jason.roadtrip.net.Along
import com.jason.roadtrip.net.Forecast
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.net.Roads
import com.jason.roadtrip.net.Router
import com.jason.roadtrip.net.Search
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.exp

/** A point the driver asked to go through: a [stop] they added, or just a point that shapes the route. */
data class Via(val name: String, val lat: Double, val lon: Double, val stop: Boolean, val km: Double = 0.0, val kind: StopKind = StopKind.PASS,
    /** A town to go past. The point is on the highway there, not in the town. */
    val past: Boolean = false) {
    val night get() = kind == StopKind.NIGHT
}

/** How directions are given. */
enum class Guide(val label: String) { VOICE("voice"), SILENT("silent"), OFF("off") }

/** Everything known about the current trip. Replaced as a whole, so drawing code never sees half a change. */
class Trip(
    val dest: Place,
    val departEpoch: Long,
    val route: Route,
    val pois: List<Poi> = emptyList(),
    val towns: List<Town> = emptyList(),
    val wx: List<WxPoint> = emptyList(),
    val wxAt: Long = 0,
    /** What's missing, in plain words, when a service didn't answer. */
    val gaps: List<String> = emptyList(),
    val vias: List<Via> = emptyList(),
    val arriveBy: Long = 0,
    val skips: List<Skip> = emptyList(),
    /** Reported road conditions; null until a province has answered. */
    val report: RoadReport? = null,
    /** Where the driver said it starts; null means wherever the phone is. */
    val start: Place? = null,
    /** Which saved trip this is. */
    val id: Long = 0,
) {
    fun copy(
        pois: List<Poi> = this.pois, towns: List<Town> = this.towns, wx: List<WxPoint> = this.wx,
        wxAt: Long = this.wxAt, gaps: List<String> = this.gaps, departEpoch: Long = this.departEpoch,
        vias: List<Via> = this.vias, arriveBy: Long = this.arriveBy, skips: List<Skip> = this.skips,
        report: RoadReport? = this.report, id: Long = this.id,
    ) = Trip(dest, departEpoch, route, pois, towns, wx, wxAt, gaps, vias, arriveBy, skips, report, start, id)

    fun wxNear(km: Double) = wx.minByOrNull { kotlin.math.abs(it.km - km) }

    /** The time zone that far along, or null when only the phone's own is known. */
    fun zoneAt(km: Double): String? = com.jason.roadtrip.core.Zones.at(route.pointAt(km)) ?: wxNear(km)?.zone?.ifEmpty { null }

    /** Seconds from UTC there, at the time of getting there. */
    fun offsetAt(km: Double, epoch: Long): Int = zoneAt(km)?.let { com.jason.roadtrip.core.Zones.offset(it, epoch) }
        ?: wxNear(km)?.utcOffsetSec ?: java.util.TimeZone.getDefault().getOffset(epoch * 1000).div(1000)
}

/** A reminder to put in front of the driver. */
class Alert(
    val id: Int, val title: String, val text: String, val icon: Int, val nav: LatLon?,
    /** Asks whether it's time for a rest, with two answers. */
    val ask: Boolean = false,
)

/**
 * Holds the trip, follows the truck along it, and works out what's ahead. Shared by the phone
 * screen, the car screen and the background service. State changes happen on the main thread;
 * network work happens on one background thread.
 */
@SuppressLint("StaticFieldLeak") // holds the application context only
object TripEngine {
    internal val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    /** New routes on their own thread: one can't wait behind a slow weather or station lookup. */
    private val roads = Executors.newSingleThreadExecutor()
    /** Files, in order. Look-ups can take minutes, and a trip has to be on disk before that. */
    private val disk = Executors.newSingleThreadExecutor()
    private var rerouting = false
    /** Weather, stations or limits are still being looked up for this trip. */
    private var filling = false
    private val listeners = LinkedHashSet<() -> Unit>()
    private lateinit var app: Context
    @Volatile private var job = 0

    var settings = Settings(autoBreaks = false, autoFuel = false); private set
    /** The driver's own key for Saskatchewan's road reports. Kept on the phone only. */
    var saskKey = ""; private set
    fun setSaskKey(k: String) {
        if (k.trim() == saskKey) return
        saskKey = k.trim()
        Roads.key = saskKey
        save()
        val id = job
        if (trip != null) io.execute { loadRoads(id) }
    }
    var trip: Trip? = null; private set
    var plan: Itinerary? = null; private set
    var busy: String? = null; private set
    var error: String? = null; private set
    /** Every trip planned, the last one opened first. */
    var saved: List<Saved> = emptyList(); private set
    /** The drive has started, so stops passed are dropped here but stay in the saved trip. */
    private var begun = false

    /** The route is being worked on: look-ups along it wait until that's done. */
    var editing = false; private set
    /** A new route is on its way; changes made now would be lost. */
    val changing get() = rerouting
    /** Trips as they were before each change, and whether their look-ups were still missing. */
    private val past = ArrayDeque<Pair<Trip, Boolean>>()
    val canUndo get() = past.isNotEmpty() && !begun

    /** True from "Start drive" until arrival or "End drive". */
    var driving = false; private set
    var here: LatLon? = null; private set
    var heading = Double.NaN; private set
    var speed = Double.NaN; private set
    var kmNow = 0.0; private set
    var fuelL = Double.NaN; private set
    var fuelFromTruck = false; private set
    /** When the truck last reported its level through Home Assistant; 0 if it hasn't, or you've set it by hand since. */
    var truckAt = 0L; private set
    /** What to assume is in the tank when leaving on a later day. */
    private var startPct = 100.0
    private var fuelSetAt = 0L
    private var usedL = 0.0
    private val usedLog = ArrayDeque<Pair<Long, Double>>()
    var sinceBreakSec = 0.0; private set
    var pace: Pace? = null; private set

    /** Totals for the drive so far, for time spent above the limit. */
    var gainedSec = 0.0; private set
    var burnedL = 0.0; private set

    /** Map colours: weather when you get there, or weather right now. */
    var wxNow = false; private set

    var onAlert: ((Alert) -> Unit)? = null
    /** Asks on the car screen while the map is showing. Otherwise the question goes out like any other reminder. */
    var onAsk: ((Alert) -> Unit)? = null

    private var lastFix: Location? = null
    private var stoppedSec = 0.0
    private var offSince = 0L
    private var lastReroute = 0L
    private var lastPlan = 0L
    private var lastWxTry = 0L
    private val alerted = HashSet<String>()
    private var lastBreakAlert = NEVER
    private var lastFuelAlertKm = NEVER
    /** How far the fuel warning went out while the map wasn't showing: 1 for low, 2 for urgent. */
    private var fuelTold = 0

    private const val NEVER = -1e9
    private const val NIGHT_KM = 15.0

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        load()
    }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    /** Redraws whatever is showing. */
    internal fun refresh() = changed()
    private fun changed() = listeners.toList().forEach { it() }

    /** Seconds since 1970. Tests swap the clock to run a whole drive at once. */
    internal var wallClock: () -> Long = { System.currentTimeMillis() / 1000 }
    fun now() = wallClock()

    // ---- planning ----

    /**
     * Plans from [start] (or the phone's location) through [vias] to [dest]. [depart] 0 = leaving now.
     * [saveAs] is the saved trip this is; 0 finds the one just like it, or saves a new one.
     */
    fun planTrip(
        dest: Place, depart: Long = 0, start: Place? = null, vias: List<Via> = emptyList(), arriveBy: Long = 0, saveAs: Long = 0, edit: Boolean = false,
        stored: Trip? = null,
    ) {
        val from = start?.let { LatLon(it.lat, it.lon) } ?: here ?: lastKnown()
        if (from == null) {
            error = "Your location isn't known yet. Allow location and try again."
            changed()
            return
        }
        val id = ++job
        error = null
        busy = "Finding the route to ${dest.name}"
        rerouting = false
        editing = edit
        opening = saved.firstOrNull { it.id == saveAs }?.title ?: dest.name
        changed()
        roads.execute {
            try {
                val route = router(listOf(from) + vias.map { LatLon(it.lat, it.lon) } + LatLon(dest.lat, dest.lon), Double.NaN)
                val keep = trip?.takeIf { it.dest == dest }?.skips ?: emptyList()
                sync(id) {
                    put(Trip(dest, if (depart > 0) depart else now(), route, vias = place(route, vias), arriveBy = arriveBy, skips = place(route, keep),
                        start = start, id = if (saveAs != 0L) saveAs else idFor(dest, start, vias)))
                }
                if (!editing) io.execute { fill(id, route) }
            } catch (e: Exception) {
                if (stored != null) return@execute useStored(id, stored, Geo.km(from, stored.route.pts.first()))
                post(id) {
                    busy = null
                    editing = false
                    opening = null
                    error = e.message ?: "Planning failed"
                }
            }
        }
    }

    /** Makes [t] the open trip, from its beginning. */
    private fun put(t: Trip) {
        if (!driving) {
            gainedSec = 0.0
            burnedL = 0.0
        }
        alerted.clear()
        lastFuelAlertKm = NEVER
        trip = t
        kmNow = 0.0
        begun = driving
        past.clear()
        if (fuelL.isNaN()) fuelL = settings.tankL
        replan()
        filling = true
        opening = null
        busy = if (editing) null else "Checking the weather on the way"
        save()
    }

    /** Opens a trip with the road it was saved with. That takes no signal. [far] is how far off its start is. */
    private fun useStored(id: Int, t: Trip, far: Double) {
        val note = if (far < 1) emptyList() else listOf("No signal, so this is the road as it was saved. It starts ${Math.round(far)} km from here.")
        // The stations and limits hardly change, so only the weather and the road reports are looked up again.
        val whole = t.pois.isNotEmpty() && t.route.limit.any { !it.isNaN() }
        sync(id) { put(t.copy(gaps = note)) }
        if (!editing) io.execute { if (whole) freshen(id) else fill(id, t.route) }
    }

    private fun freshen(id: Int) {
        if (id != job) return
        val r = runCatching { loadWx(id) }
        post(id) { busy = "Checking road conditions" }
        loadRoads(id)
        post(id) {
            val t = trip
            if (r.isFailure && t != null) trip = t.copy(gaps = t.gaps + if (t.wx.isEmpty()) "Weather didn't load (${r.exceptionOrNull()?.message})."
                else "The weather didn't load, so this is the forecast from ${time(t.wxAt, t.offsetAt(0.0, t.wxAt))}.")
            busy = null
            filling = false
            replan()
            save()
        }
    }

    // ---- saved trips ----

    private fun idFor(dest: Place, start: Place?, vias: List<Via>): Long {
        fun key(l: List<Via>) = l.map { LatLon(it.lat, it.lon) }
        return saved.firstOrNull { it.dest == dest && it.start == start && key(it.vias) == key(vias) }?.id ?: newId()
    }

    private fun newId() = maxOf(System.currentTimeMillis(), (saved.maxOfOrNull { it.id } ?: 0) + 1)

    /** Keeps the saved trip in step with the open one, until the drive starts. */
    private fun keep() {
        val t = trip ?: return
        if (begun || t.id == 0L) return
        val s = Saved(t.id, saved.firstOrNull { it.id == t.id }?.name ?: "", t.dest, t.start, t.vias, if (t.departEpoch > now() + 60) t.departEpoch else 0, t.arriveBy)
        saved = listOf(s) + saved.filter { it.id != s.id }.take(99)
    }

    /** The name of the trip being opened, until it's there. */
    var opening: String? = null; private set

    /** True while there's something left to drive and the drive isn't going. */
    fun canStart(): Boolean = trip.let { it != null && !driving && it.route.totalKm - kmNow > 1 }

    /** Set off already, and stopped for now. */
    val paused get() = trip != null && !driving && begun && kmNow >= 1

    /** The open trip can carry on from here, so there's nothing to open again. */
    private fun fits(t: Trip): Boolean {
        val p = here ?: return true
        if (driving) return true
        if (kmNow < 1) return t.start != null || Geo.km(p, t.route.pts.first()) < 1
        return t.route.totalKm - kmNow > 5 && Geo.km(p, t.route.pointAt(kmNow)) < 5
    }

    /**
     * Opens a saved trip. Times that have passed are dropped. The road it was saved with is used when the phone is
     * where that road starts, or when there's no signal to ask for another.
     */
    fun openTrip(s: Saved, edit: Boolean = false) {
        val t = trip
        if (t != null && t.id == s.id && (driving || !begun || !edit) && fits(t)) {
            error = null
            return if (edit) beginEdit() else changed()
        }
        val id = ++job
        error = null
        rerouting = false
        busy = "Opening ${s.title}"
        opening = s.title
        changed()
        val depart = if (s.depart > now()) s.depart else 0
        val by = if (s.arriveBy > now()) s.arriveBy else 0
        disk.execute {
            val k = runCatching { TripJson.read(JSONObject(roadFile(s.id).readText())) }.getOrNull()
                ?.takeIf { k -> k.dest == s.dest && k.start == s.start && k.vias.map { it.copy(km = 0.0) } == s.vias.map { it.copy(km = 0.0) } }
                ?.copy(departEpoch = if (depart > 0) depart else now(), arriveBy = by, id = s.id)
            sync(id) { editing = edit }
            val p = here ?: lastKnown()
            val near = k != null && (s.start != null || p == null || Geo.km(p, k.route.pts.first()) < 1)
            if (near) useStored(id, k!!, 0.0) else post(id) { planTrip(s.dest, depart, s.start, s.vias, by, s.id, edit, k) }
        }
    }

    /** Where the road of a saved trip is kept. */
    private fun roadFile(id: Long) = File(File(app.filesDir, "trips").apply { mkdirs() }, "$id.json")

    private fun list(l: List<Saved>) {
        saved = l
        save()
        changed()
    }

    fun renameTrip(id: Long, name: String) = list(saved.map { if (it.id == id) it.copy(name = name.trim()) else it })
    fun copyTrip(s: Saved) {
        val id = newId()
        disk.execute { runCatching { roadFile(s.id).copyTo(roadFile(id), true) } }
        list(saved.flatMap { if (it.id == s.id) listOf(it.copy(id = id, name = "${it.title} (copy)"), it) else listOf(it) })
    }

    /** Its road stays until the app starts again, in case it's put back. */
    fun deleteTrip(id: Long) {
        // Left open, it would be saved again.
        if (!driving && trip?.id == id) clearTrip()
        list(saved.filter { it.id != id })
    }
    fun putBack(s: Saved, at: Int) = list(saved.toMutableList().apply { add(at.coerceIn(0, size), s) })

    // ---- working on the route ----

    fun beginEdit() {
        if (trip == null) return
        editing = true
        changed()
    }

    /** Looks up what the finished route still needs. */
    fun endEdit() {
        if (!editing) return
        editing = false
        val t = trip
        if (t != null && filling && busy == null) {
            val id = job
            io.execute { fill(id, t.route) }
        }
        changed()
    }

    fun undo() {
        val now = trip ?: return
        if (!canUndo) return
        val (t, unfinished) = past.removeLast()
        val id = ++job
        rerouting = false
        busy = null
        error = null
        trip = t.copy(departEpoch = now.departEpoch, arriveBy = now.arriveBy)
        kmNow = 0.0
        filling = unfinished
        replan()
        save()
        changed()
        if (unfinished && !editing) io.execute { fill(id, t.route) }
    }

    /** Runs the trip through these places instead. */
    fun reshape(vias: List<Via>, dest: Place? = null) {
        val t = trip ?: return
        swap(t, origin(t), { vias }, "Changing the route", dest = dest ?: t.dest)
    }

    /** Moves the start; null = the phone's location. */
    fun startFrom(p: Place?) {
        val t = trip ?: return
        swap(t, p?.let { LatLon(it.lat, it.lon) } ?: here ?: origin(t), { t.vias.filter { it.km > kmNow } }, "Changing the route", start = p)
    }

    /**
     * Pulls the route over to [p]: from the point [moving], or from the route itself at [km]. A spot
     * is moved to a road of at least [least] importance if there is one within [reach] km.
     */
    fun pull(p: LatLon, least: String?, reach: Double, km: Double, moving: Via?) {
        val t = trip ?: return
        swap(t, origin(t), {
            val q = least?.let { runCatching { onRoad(p, it) }.getOrNull() }?.takeIf { Geo.km(it, p) < reach } ?: p
            val v = Via("", q.lat, q.lon, false)
            val left = t.vias.filter { it.km > kmNow }
            if (moving != null) left.map { if (it == moving) v else it }
            else if (km.isNaN()) Edits.add(left, v, origin(t), LatLon(t.dest.lat, t.dest.lon))
            else left.filter { it.km < km } + v + left.filter { it.km >= km }
        }, "Changing the route")
    }

    /** Looks up weather, stations and limits for [route]. Runs on the io thread. */
    private fun fill(id: Int, route: Route) {
        if (id != job) return
        post(id) {
            busy = "Checking the weather on the way"
            filling = true
        }
        var gaps = listOf<String>()
        try {
            loadWx(id)
        } catch (e: Exception) {
            gaps = gaps + "Weather didn't load (${e.message})."
        }
        post(id) { busy = "Checking road conditions" }
        loadRoads(id)
        if (id != job) return
        post(id) { busy = "Finding fuel and rest stops" }
        try {
            val f = Along.parse(Along.load(route), route)
            sync(id) {
                // The forecast points were loaded before the town names were known.
                trip = trip?.let { t ->
                    t.copy(pois = f.pois, towns = f.towns, wx = t.wx.mapIndexed { i, w ->
                        if (i == t.wx.size - 1) w else w.named(nameAt(f.towns, w.km))
                    })
                }
                replan()
            }
        } catch (e: Exception) {
            gaps = gaps + "Fuel stations didn't load (${e.message}). Stops show where you'll need one."
        }
        post(id) {
            trip = trip?.copy(gaps = gaps)
            busy = "Reading speed limits"
            replan()
            save()
        }
        class Dropped : Exception()
        val n = try {
            Router.loadLimits(route) {
                // Minutes of work for a route nobody is looking at any more would hold up the next one.
                if (id != job) throw Dropped()
                post(id) { }
            }
        } catch (e: Dropped) {
            return
        }
        post(id) {
            if (n == 0) trip = trip?.copy(gaps = gaps + "Speed limits didn't load, so the pace meter is off.")
            busy = null
            filling = false
            save()
        }
    }

    private var topping = false
    private var topAt = 0L
    private var topWait = 30L

    /** Swapped out in tests. */
    internal var askLimits: (Route, IntRange) -> Int = Router::limits

    /**
     * Fetches what the plan is still missing on the road ahead: a dead zone, an app update or a restart can cut the
     * first look short, and a new route has stretches nobody asked about. One request at a time, the nearest road first.
     */
    private fun topUp() {
        val t = trip ?: return
        if (topping || filling || rerouting || editing || busy != null || now() - topAt < topWait) return
        val part = t.route.unasked(kmNow)
        val bare = t.pois.isEmpty() && t.towns.isEmpty()
        if (part == null && !bare) return
        topping = true
        topAt = now()
        io.execute {
            val ok = runCatching { if (part != null) askLimits(t.route, part) }.isSuccess
            val found = if (!bare || !ok) null else runCatching { Along.parse(Along.load(t.route), t.route) }.getOrNull()
            main.post {
                topping = false
                // Every failure waits longer, up to five minutes.
                topWait = if (ok && (!bare || found != null)) 5 else (topWait * 2).coerceIn(30, 300)
                val cur = trip
                if (cur != null && cur.route === t.route) {
                    if (found != null) trip = cur.copy(pois = found.pois, towns = found.towns)
                    if (ok) trip = trip!!.copy(gaps = cur.gaps.filterNot { it.startsWith("Speed limits didn't load") || (found != null && it.startsWith("Fuel stations")) })
                    replan()
                    save()
                }
                changed()
            }
        }
    }

    private fun post(id: Int, f: () -> Unit) = main.post {
        if (id == job) {
            f()
            changed()
        }
    }

    /** Same as [post], but waits for it, so the next step on the io thread sees the result. */
    private fun sync(id: Int, f: () -> Unit) {
        val done = java.util.concurrent.CountDownLatch(1)
        main.post {
            try {
                if (id == job) {
                    f()
                    changed()
                }
            } finally {
                done.countDown()
            }
        }
        done.await()
    }

    /** Runs on the io thread. When nobody answers, the last report stays, with its time on it. */
    private fun loadRoads(id: Int) {
        if (id != job) return
        val r = trip?.route ?: return
        val rep = runCatching { Roads.load(r, now()) }.getOrNull() ?: return
        post(id) {
            trip = trip?.copy(report = rep)
            save()
        }
    }

    /** Runs on the io thread. */
    private fun loadWx(id: Int) {
        if (id != job) return
        val t = trip ?: return
        val p = plan ?: return
        val from = kmNow
        val left = t.route.totalKm - from
        val n = (left / 40).toInt().coerceIn(3, 24)
        val kms = (0..n).map { from + left * it / n }
        val days = ((p.arrival - now()) / 86400).toInt() + 3
        val body = Forecast.load(t.route, kms, days)
        val names = kms.mapIndexed { i, km ->
            if (i == n) t.dest.name else nameAt(t.towns, km)
        }
        val wx = Forecast.parse(body, kms, names)
        post(id) {
            trip = trip?.copy(wx = wx, wxAt = now())
            replan()
        }
    }

    private fun nameAt(towns: List<Town>, km: Double) = Planner.townNear(towns, km).ifEmpty { "km ${km.toInt()}" }

    internal fun replan() {
        val t = trip ?: return
        val start = if (driving) now() else maxOf(t.departEpoch, now())
        val fuel = if (later()) settings.tankL * startPct / 100 else if (fuelL.isNaN()) settings.tankL else fuelL
        plan = Planner.plan(t.route, t.pois, t.towns, kmNow, start, fuel, sinceBreakSec, settings,
            own(t), t.arriveBy, t.skips)
        lastPlan = now()
        if (driving) Versus.begin(this)
    }

    /**
     * True while planning a trip for another day. What's in the tank today says nothing about then,
     * so the plan assumes a fill-up before leaving until the day comes.
     */
    fun later(): Boolean {
        val t = trip ?: return false
        return !driving && kmNow < 1 && t.departEpoch - now() > 12 * 3600
    }

    // ---- choices ----

    private fun spoken(sec: Double): String {
        val m = Math.round(sec / 60).toInt()
        val h = m / 60
        val hours = if (h == 1) "1 hour" else "$h hours"
        return if (h == 0) "$m minutes" else if (m % 60 < 5) hours else "$hours and ${m % 60} minutes"
    }

    /** Where to rest next: a real place a few minutes up the road at least, or else a town. */
    fun restSpot(): Place? {
        val t = trip ?: return null
        val from = kmNow + 4
        t.pois.filter { it.km > from && it.km < kmNow + 60 && it.km < t.route.totalKm - 1 }.minByOrNull { it.km + it.offKm * 6 }
            ?.let { return Place(it.name, Planner.townNear(t.towns, it.km), it.lat, it.lon) }
        return t.towns.filter { it.km > from && it.km < kmNow + 90 && it.offKm < 4 && it.rank <= 2 }.minByOrNull { it.km + it.offKm * 6 }
            ?.let { x -> t.route.pointAt(x.km).let { Place(x.name, "", it.lat, it.lon) } }
    }

    /** Places to rest from here on, nearest first: one for each spot along the road. */
    fun restSpots(): List<Pair<Double, Place>> {
        val t = trip ?: return emptyList()
        val l = spread(t.pois.filter { it.km > kmNow + 4 && it.km < kmNow + 150 && it.km < t.route.totalKm - 1 })
            .map { it.km to Place(it.name, Planner.townNear(t.towns, it.km), it.lat, it.lon) }
        return l.ifEmpty { listOfNotNull(restSpot()).map { t.route.snap(LatLon(it.lat, it.lon), kmNow, kmNow + 100).km to it } }
    }

    /** Leaves the one closest to the road out of places that are next to each other. */
    internal fun spread(l: List<com.jason.roadtrip.core.Poi>): List<com.jason.roadtrip.core.Poi> {
        val out = ArrayList<com.jason.roadtrip.core.Poi>()
        var from = NEVER
        for (p in l.sortedBy { it.km }) {
            if (p.km - from > 3) {
                out += p
                from = p.km
            } else if (p.offKm < out.last().offKm) out[out.size - 1] = p
        }
        return out
    }

    /** Adds a rest at [at], or the next good place, and starts the timer over. Returns what to tell the driver. */
    fun restSoon(at: Place? = null): String {
        val t = trip ?: return "No trip planned"
        val p = at ?: restSpot() ?: return "No place to stop is mapped in the next hour"
        val away = (t.route.snap(LatLon(p.lat, p.lon), kmNow, kmNow + 160).km - kmNow).toInt()
        sinceBreakSec = 0.0
        lastBreakAlert = NEVER
        addStop(p, StopKind.BREAK)
        return "Rest at ${p.name}${if (p.detail.isEmpty() || p.detail == p.name) "" else ", ${p.detail}"}, in $away km"
    }

    /** Leaves a planned stop out. A break just goes; fuel moves to another station if it's still needed. */
    fun skip(s: Stop) {
        trip = trip?.let { it.copy(skips = it.skips + Skip(s.km, s.lat, s.lon, s.rest, s.fuel)) }
        replan()
        save()
        changed()
        coverWx()
    }

    fun unskip() {
        trip = trip?.copy(skips = emptyList())
        replan()
        save()
        changed()
        coverWx()
    }

    fun updateSettings(s: Settings) {
        val pct = if (fuelL.isNaN()) null else fuelL / settings.tankL * 100
        settings = s
        if (pct != null) fuelL = s.tankL * pct / 100
        replan()
        save()
        changed()
    }

    fun setFuelPct(pct: Double) {
        if (later()) startPct = pct.coerceIn(0.0, 100.0) else {
            fuelL = settings.tankL * pct.coerceIn(0.0, 100.0) / 100
            byHand()
        }
        replan()
        save()
        changed()
    }

    fun setDepart(epoch: Long) {
        trip = trip?.copy(departEpoch = if (epoch > 0) epoch else now())
        replan()
        save()
        changed()
        coverWx()
    }

    /** The saved forecast may not reach a new arrival time. */
    private fun coverWx() {
        val t = trip ?: return
        if (t.wx.isNotEmpty() && t.wx.last().at(plan?.arrival ?: 0) == null) refreshWx()
    }

    /** Sets when to be at the destination; 0 clears it. */
    fun setArriveBy(epoch: Long) {
        trip = trip?.copy(arriveBy = epoch)
        replan()
        save()
        changed()
        coverWx()
    }

    /** Changes what one of the driver's stops is for. */
    fun setKind(at: LatLon, kind: StopKind) {
        if (!begun) trip?.let { past.addLast(it to filling) }
        trip = trip?.let { t -> t.copy(vias = t.vias.map { if (it.lat == at.lat && it.lon == at.lon) it.copy(kind = kind, past = it.past && kind == StopKind.PASS) else it }) }
        replan()
        save()
        changed()
        coverWx()
    }

    /** Moves one of the driver's stops to a real place, or adds it when [at] is null. */
    fun moveStop(at: LatLon?, p: Place, kind: StopKind) {
        val t = trip ?: return
        val old = if (at == null) null else t.vias.firstOrNull { it.lat == at.lat && it.lon == at.lon && it.km > kmNow }
        if (old == null) addStop(p, kind)
        else change(t, t.vias.filter { it.km > kmNow }.map { if (it === old) Via(p.name, p.lat, p.lon, true, kind = kind) else it })
    }

    /**
     * Puts a place found by name into the trip. It takes over from the driver's own stop at [at] when that was for the
     * same thing; otherwise, like a burger near the hotel, it's one more stop. Returns the name it replaced.
     */
    fun addFound(p: Place, kind: StopKind, at: LatLon?): String? {
        val old = trip?.vias?.firstOrNull { at != null && it.lat == at.lat && it.lon == at.lon && it.km > kmNow && it.kind == kind }
        moveStop(if (old != null) at else null, p, kind)
        return old?.name
    }

    /** What was looked for by name before, newest first. */
    val hunts get() = (prefs.getString("hunts", "") ?: "").split("\n").filter { it.isNotEmpty() }

    fun hunted(q: String) {
        val s = q.trim().replace("\n", " ")
        prefs.edit().putString("hunts", (listOf(s) + hunts.filter { !it.equals(s, true) }).take(6).joinToString("\n")).apply()
    }

    /** Names to look for with one tap, in the driver's own order. */
    var favourites: List<String>
        get() = (prefs.getString("favourites", null) ?: "A&W\nTim Hortons").split("\n").filter { it.isNotEmpty() }
        set(l) = prefs.edit().putString("favourites", l.map { it.trim().replace("\n", " ") }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(12).joinToString("\n")).apply()

    /**
     * Keeps the trip on the highway it takes past the town [p], and remembers the town. A stop in that town's
     * centre at [instead] goes, and the road is worked out without it first. Returns what's wrong, if anything.
     */
    fun goPast(p: Place, instead: LatLon? = null): String? {
        val t = trip ?: return null
        val far = "The route doesn't come near ${p.name}. Add it as a town to go into instead."
        if (instead == null && t.route.snap(LatLon(p.lat, p.lon), kmNow).offKm > 25) return far
        val from = origin(t)
        val left = t.vias.filter { it.km > kmNow }
        val base = left.filter { instead == null || it.lat != instead.lat || it.lon != instead.lon }
        swap(t, from, {
            val r = if (base.size == left.size) t.route else router(listOf(from) + base.map { LatLon(it.lat, it.lon) } + LatLon(t.dest.lat, t.dest.lon), Double.NaN)
            val at = r.snap(LatLon(p.lat, p.lon), if (r === t.route) kmNow else 0.0)
            if (at.offKm > 25) throw java.io.IOException(far)
            val on = r.pointAt(at.km)
            val i = place(r, base).count { it.km < at.km }
            base.toMutableList().apply { add(i, Via(p.name, on.lat, on.lon, true, past = true)) }
        }, "Going past ${p.name}")
        return null
    }

    /** Runs the route right up to a planned stop, which becomes the driver's own. */
    fun guideTo(s: Stop) = addStop(Place(s.name, s.town, s.lat, s.lon), if (s.fuel) StopKind.FUEL else StopKind.BREAK)

    /** Adds a stop where it lengthens the trip least, and plans the route again. */
    fun addStop(p: Place, kind: StopKind = StopKind.PASS) {
        val t = trip ?: return
        // Choosing a rest starts the timer over. So does stopping for it.
        if (kind == StopKind.BREAK) {
            sinceBreakSec = 0.0
            lastBreakAlert = NEVER
        }
        change(t, Edits.add(t.vias.filter { it.km > kmNow }, Via(p.name, p.lat, p.lon, true, kind = kind), origin(t), LatLon(t.dest.lat, t.dest.lon)))
    }

    /** How far the planned start is from the phone, before setting off. A big gap usually means a wrong start. */
    fun startGapKm(): Double {
        val t = trip ?: return 0.0
        if (t.start != null) return 0.0
        val p = here ?: return 0.0
        return if (driving || kmNow > 1) 0.0 else Geo.km(p, t.route.pts.first())
    }

    /** Plans the same trip again from where the phone is. */
    fun startHere() {
        val t = trip ?: return
        planTrip(t.dest, t.departEpoch, null, t.vias, t.arriveBy, t.id)
    }

    fun removeStop(at: LatLon) {
        val t = trip ?: return
        change(t, t.vias.filter { it.km > kmNow && !(it.lat == at.lat && it.lon == at.lon) })
    }

    private fun change(t: Trip, vias: List<Via>) = swap(t, origin(t), { vias }, "Changing the route")

    /** A trip planned from somewhere else keeps its own starting point until the drive begins. */
    private fun origin(t: Trip) = if (driving || kmNow > 0) here ?: t.route.pointAt(kmNow) else t.route.pts.first()

    /** Swapped out in tests, which have no network. */
    internal var router: (List<LatLon>, Double) -> Route = Router::route
    internal var onRoad: (LatLon, String) -> LatLon? = Router::roadNear

    /** Gets a new route for the same trip and carries over what's still true of it. */
    private fun swap(
        t: Trip, from: LatLon, places: () -> List<Via>, why: String, dir: Double = Double.NaN, dest: Place = t.dest, start: Place? = t.start,
    ) {
        val id = ++job
        val unfinished = filling
        rerouting = true
        error = null
        opening = null
        busy = why
        changed()
        roads.execute {
            val r = runCatching {
                val vias = places()
                val route = router(listOf(from) + vias.map { LatLon(it.lat, it.lon) } + LatLon(dest.lat, dest.lon), dir)
                // A forecast for the old destination says nothing about a new one.
                val moved = dest != t.dest
                val share = if (moved) 0.0 else Carry.limits(t.route, route)
                // The same trip on the new road. Limits and stations stay unknown on the new part.
                share to Trip(
                    dest, t.departEpoch, route, Carry.pois(t.pois, route), Carry.towns(t.towns, t.route, route),
                    if (moved) emptyList() else Carry.wx(t.wx, t.route, route), t.wxAt, t.gaps, place(route, vias), t.arriveBy, place(route, t.skips),
                    t.report?.on(t.route, route), start, t.id,
                )
            }
            var look: Route? = null
            sync(id) {
                busy = null
                rerouting = false
                r.onSuccess { (share, n) ->
                    if (!begun) {
                        past.addLast(t to unfinished)
                        if (past.size > 30) past.removeFirst()
                    }
                    // Times set while the route was on its way still count.
                    val now = trip ?: t
                    trip = n.copy(departEpoch = now.departEpoch, arriveBy = now.arriveBy)
                    filling = unfinished || share < .85
                    if (filling && !editing) look = n.route
                    kmNow = 0.0
                    alerted.clear()
                    lastFuelAlertKm = NEVER
                    cue = null
                    rerouteWait = 15
                    replan()
                    save()
                }.onFailure {
                    rerouteWait = (rerouteWait * 2).coerceAtMost(120)
                    if (!driving) error = "Couldn't change the route: ${it.message}"
                    if (unfinished && !editing) look = t.route
                }
            }
            look?.let { route -> io.execute { fill(id, route) } }
        }
    }

    /** Puts the driver's points on a new route, in order. */
    private fun place(route: Route, vias: List<Via>): List<Via> {
        var at = 0.0
        return vias.map { v ->
            at = route.firstPass(LatLon(v.lat, v.lon), at)
            v.copy(km = at)
        }
    }

    @JvmName("placeSkips")
    private fun place(route: Route, skips: List<Skip>) = skips.mapNotNull { k ->
        val at = route.snap(LatLon(k.lat, k.lon))
        if (at.offKm < 10 && at.km > 0) k.copy(km = at.km) else null
    }

    private fun byHand() {
        fuelSetAt = now()
        truckAt = 0
    }

    fun fuelPct(): Double? = if (later()) startPct else if (fuelL.isNaN()) null else fuelL / settings.tankL * 100

    fun filledUp() {
        fuelL = settings.tankL
        byHand()
        lastFuelAlertKm = NEVER
        replan()
        save()
        changed()
    }

    /** Level reported by the truck itself, when Sync shares it. */
    fun truckFuel(pct: Double) {
        if (pct !in 1.0..100.0) return
        fuelFromTruck = true
        fuelL = settings.tankL * pct / 100
    }

    /**
     * The truck's own level, sent on by Home Assistant. It arrives late and only around key on and
     * key off, so what was burned since [at] comes off it, and driving is estimated until the next one.
     */
    fun truckReading(pct: Double, at: Long) {
        if (fuelFromTruck || pct !in 0.0..100.0 || at <= maxOf(truckAt, fuelSetAt) || at > now() + 300) return
        val then = usedLog.lastOrNull { it.first <= at }?.second ?: usedLog.firstOrNull()?.second ?: usedL
        fuelL = (settings.tankL * pct / 100 - (usedL - then)).coerceAtLeast(0.0)
        truckAt = at
        replan()
        save()
        changed()
    }

    fun toggleWx() {
        wxNow = !wxNow
        changed()
    }

    fun startDrive() {
        if (trip == null) return
        endEdit()
        begun = true
        past.clear()
        driving = true
        held = false
        kept = Double.NaN
        Versus.starting(kmNow)
        fuelTold = 0
        cue = null
        rerouteWait = 15
        // Setting off from the overnight stop: that night is done.
        trip = trip?.let { t -> t.copy(vias = t.vias.map { if (it.night && it.km < kmNow + NIGHT_KM) it.copy(kind = StopKind.PASS) else it }) }
        sinceBreakSec = 0.0
        lastBreakAlert = NEVER
        gainedSec = 0.0
        burnedL = 0.0
        alerted.clear()
        lastFuelAlertKm = NEVER
        replan()
        save()
        changed()
        // A trip planned by an older build has no directions in it.
        trip?.let { if (it.route.turns.isEmpty() && guide != Guide.OFF && busy == null && here != null) change(it, viasAhead(it.vias, kmNow, here!!)) }
    }

    fun endDrive() {
        driving = false
        if (kmNow < 1) begun = false
        save()
        changed()
    }

    fun clearTrip() {
        job++
        trip = null
        plan = null
        busy = null
        opening = null
        rerouting = false
        filling = false
        editing = false
        begun = false
        past.clear()
        error = null
        driving = false
        pace = null
        Versus.clear()
        save()
        changed()
    }

    // ---- driving ----

    private val gps = LocationListener { onFix(it) }
    private var gpsUsers = 0

    fun hasLocationPermission() =
        app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun lastKnown(): LatLon? {
        if (!hasLocationPermission()) return null
        val lm = app.getSystemService(LocationManager::class.java)
        return listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { runCatching { @SuppressLint("MissingPermission") val l = lm.getLastKnownLocation(it); l }.getOrNull() }
            .maxByOrNull { it.time }?.let { LatLon(it.latitude, it.longitude) }
    }

    /** Each visible screen and the drive service hold location updates open while they need them. */
    @SuppressLint("MissingPermission")
    fun acquireGps() {
        gpsUsers++
        if (gpsUsers > 1 || !hasLocationPermission()) return
        lastKnown()?.let { if (here == null) here = it }
        val lm = app.getSystemService(LocationManager::class.java)
        val p = if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER
        else LocationManager.FUSED_PROVIDER
        runCatching { lm.requestLocationUpdates(p, 1000L, 0f, gps, Looper.getMainLooper()) }
        // Satellites can take minutes indoors, and the last known place may be from another town.
        runCatching {
            lm.getCurrentLocation(LocationManager.FUSED_PROVIDER, null, app.mainExecutor) { l ->
                if (l != null && lastFix.let { it == null || it.elapsedRealtimeNanos < l.elapsedRealtimeNanos }) {
                    here = LatLon(l.latitude, l.longitude)
                    changed()
                }
            }
        }
    }

    fun releaseGps() {
        gpsUsers = (gpsUsers - 1).coerceAtLeast(0)
        if (gpsUsers == 0) app.getSystemService(LocationManager::class.java).removeUpdates(gps)
    }

    /** Called after the location permission is granted while screens already hold updates. */
    fun restartGps() {
        val n = gpsUsers
        if (n == 0) return
        app.getSystemService(LocationManager::class.java).removeUpdates(gps)
        gpsUsers = 0
        acquireGps()
        gpsUsers = n
    }

    fun onFix(loc: Location) {
        val prev = lastFix
        lastFix = loc
        val p = LatLon(loc.latitude, loc.longitude)
        here = p
        Whereabouts.fix(app, loc)
        topUp()
        val dt = if (prev == null) 0.0 else ((loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9)
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6 else Double.NaN
        if (!kmh.isNaN()) {
            // Smooth over a few seconds so the pace numbers don't flicker.
            speed = if (speed.isNaN() || dt > 30) kmh else speed + (kmh - speed) * (1 - exp(-dt / 4))
        }
        if (loc.hasBearing() && kmh > 8) heading = loc.bearing.toDouble()

        val t = trip
        if (t == null || !driving) {
            // Someone is looking at a trip planned a while ago.
            if (t != null && now() - t.wxAt > 1800 && now() - lastWxTry > 300 && busy == null) refreshWx()
            changed()
            return
        }
        val r = t.route
        // Look close by first, so a trip out and back on one road doesn't jump to the way home.
        var s = r.snap(p, kmNow - 1, kmNow + 5)
        if (s.offKm > 0.3) s = r.snap(p, kmNow - 1, kmNow + 60)
        if (s.offKm > 0.3) s = r.snap(p)
        if (s.offKm < 0.3) {
            val d = s.km - kmNow
            if (d in 0.0..5.0) burn(r, d, kmh, dt)
            kmNow = s.km
        }
        // Giving directions needs a new route within seconds; just tracking can wait and see.
        val far = if (guiding) maxOf(.06, loc.accuracy * 2 / 1000.0) else .8
        if (s.offKm <= far) offSince = 0 else if (kmh > (if (guiding) 12 else 30)) {
            if (offSince == 0L) offSince = now()
            if (now() - offSince >= (if (guiding) 7 else 45) && now() - lastReroute > (if (guiding) rerouteWait else 180) && !rerouting) {
                lastReroute = now()
                offSince = 0
                val km = kmNow
                swap(t, p, { viasAhead(t.vias, km, p) }, "Finding a new route", if (loc.hasBearing() && kmh > 15) loc.bearing.toDouble() else Double.NaN)
                if (guide == Guide.VOICE && !held) onSay?.invoke("Finding a new route")
                return
            }
        }

        hold(r, kmh, dt)

        // A stop of five minutes counts as a break.
        if (dt in 0.0..600.0 && !kmh.isNaN()) {
            if (kmh < 4) {
                stoppedSec += dt
                Versus.stopped(stoppedSec, dt)
                if (stoppedSec >= 300) {
                    sinceBreakSec = 0.0
                    lastBreakAlert = NEVER
                }
                // Parked for the night: stop following, so the phone isn't running GPS until morning.
                val bed = t.vias.firstOrNull { it.night && kotlin.math.abs(it.km - kmNow) < NIGHT_KM }
                if (bed != null && stoppedSec >= 5400) {
                    // Counted from when the truck parked, so the morning doesn't slip as the evening goes on.
                    val go = Planner.plan(
                        r, t.pois, t.towns, kmNow, now() - stoppedSec.toLong(), fuelL, 0.0, settings, own(t), t.arriveBy, t.skips,
                    ).stops.firstOrNull { it.night }?.let { it.eta + it.minutes * 60L } ?: 0
                    trip = t.copy(
                        departEpoch = maxOf(go, now()),
                        vias = t.vias.map { if (it === bed) it.copy(kind = StopKind.PASS) else it },
                    )
                    stoppedSec = 0.0
                    Versus.log(this, now() - 5400)
                    replan()
                    endDrive()
                    return
                }
            } else {
                stoppedSec = 0.0
                sinceBreakSec += dt
            }
        }

        cues(kmh)
        // With directions on, see the driver to the door; otherwise the last stretch is theirs.
        val left = r.totalKm - kmNow
        if (s.offKm < 0.5 && (left < .05 || (left < .5 && (!guiding || kmh < 4)))) {
            Versus.log(this, now())
            endDrive()
            return
        }
        // Passing a skipped break counts as having taken it.
        if (t.skips.any { it.rest && it.km <= kmNow }) {
            sinceBreakSec = 0.0
            lastBreakAlert = NEVER
            trip = t.copy(skips = t.skips.map { if (it.km <= kmNow) it.copy(rest = false) else it })
        }
        pace = if (kmh > 60) Pace.of(r, kmNow, speed, r.limitAt(kmNow), fuelL, settings, dayEnd()) else null
        if (now() - lastPlan >= 20) {
            replan()
            checkAlerts()
            save(light = true)
        }
        if (now() - t.wxAt > 1800 && now() - lastWxTry > 300 && busy == null) refreshWx()
        changed()
    }

    /**
     * What to keep going through after leaving the route: stops not reached yet, and route points far
     * enough ahead that they don't just pull the truck back to the road it left.
     */
    internal fun viasAhead(vias: List<Via>, km: Double, at: LatLon) = vias.filter {
        it.km > km && (it.night || Geo.km(at.lat, at.lon, it.lat, it.lon) > (if (it.stop) 2.0 else 30.0))
    }

    private fun burn(r: Route, d: Double, kmh: Double, dt: Double) {
        val v = if (kmh.isNaN()) 90.0 else kmh
        val l = d * settings.per100At(v) / 100
        usedL += l
        if (usedLog.isEmpty() || now() - usedLog.last().first >= 30) usedLog.addLast(now() to usedL)
        if (usedLog.size > 1500) usedLog.removeFirst()
        if (!fuelFromTruck) fuelL = (fuelL - l).coerceAtLeast(0.0)
        val lim = r.limitAt(kmNow)
        if (!lim.isNaN() && lim >= 80 && v > lim && dt in 0.1..30.0) {
            gainedSec += d / lim * 3600 - d / v * 3600
            burnedL += d * (settings.per100At(v) - settings.per100At(lim)) / 100
        }
    }

    // ---- turn-by-turn ----

    var guide = Guide.VOICE; private set
    /** Quiet for this drive because another app is giving directions. */
    var held = false; private set
    val guiding get() = driving && guide != Guide.OFF && !held && (trip?.route?.turns?.isNotEmpty() ?: false)
    var onSay: ((String) -> Unit)? = null
    private var cue: Turn? = null
    private var cueStage = 0
    private var rerouteWait = 15L

    /** The truck's map turns so the road ahead points up, instead of keeping north there. */
    var trackUp = true; private set

    /** The truck screen's colours. */
    enum class Look { AUTO, LIGHT, DARK }

    /** AUTO goes along with Android Auto, which goes by day and night. */
    var look = Look.AUTO; private set

    /** The arrival bar shows the next stop instead of where the day ends. */
    var barNext = false; private set

    /** On long stretches the truck's gauge cluster also shows the next stop and warnings. */
    var clusterInfo = true; private set

    fun showOnCluster(on: Boolean) {
        clusterInfo = on
        save()
        changed()
    }

    fun swapBar() {
        barNext = !barNext
        save()
        changed()
    }

    var theme = com.jason.roadtrip.render.Theme.STANDARD; private set

    fun wear(t: com.jason.roadtrip.render.Theme) {
        theme = t
        save()
        changed()
    }

    fun nextLook() {
        look = Look.entries[(look.ordinal + 1) % Look.entries.size]
        save()
        changed()
    }

    fun turnMap(on: Boolean) {
        trackUp = on
        save()
        changed()
    }

    fun setGuide(g: Guide) {
        guide = g
        held = false
        save()
        changed()
    }

    /** Another app took over the directions. They come back with the next drive, or by turning them on. */
    fun holdGuide() {
        held = true
        changed()
    }

    /** Turns and the driver's own stops, from here on. */
    fun turnsAhead(): List<Turn> {
        val t = trip ?: return emptyList()
        val own = t.vias.filter { it.stop && !it.past && it.km > kmNow + .015 && it.km < t.route.totalKm - .05 }
            .map { Turn(it.km, Move.STOP, "Arrive at ${it.name}", "", "You're at ${it.name}") }
        return (t.route.turns.filter { it.km > kmNow + .015 } + own).sortedBy { it.km }
    }

    fun nextTurn() = turnsAhead().firstOrNull()

    /**
     * How far over the limit (or under it) the driver has been holding on the highway. Pulling out, slowing for a
     * turn or passing someone doesn't count, only a speed that's kept up. Not a number until there's been one.
     */
    var kept = Double.NaN; private set
    private var steadyAt = Double.NaN
    private var steadyFor = 0.0

    /** True while the plan's own times know better than the pace. */
    internal var trustPlan: () -> Boolean = { false }

    private fun paced() = driving && !kept.isNaN() && !trustPlan()

    /** On the highway, but not long enough yet to know the pace. */
    fun findingPace() = driving && kept.isNaN() && !trustPlan() && (trip?.route?.limitAt(kmNow) ?: Double.NaN) >= 80

    private fun hold(r: Route, kmh: Double, dt: Double) {
        val lim = r.limitAt(kmNow)
        // A short stretch without a known limit says nothing about the pace.
        if (lim.isNaN() && kmh >= 50 && dt in 0.0..30.0) return
        if (kmh.isNaN() || lim.isNaN() || lim < 80 || kmh < 50 || dt !in 0.0..30.0) {
            steadyAt = Double.NaN
            return
        }
        if (steadyAt.isNaN() || abs(kmh - steadyAt) > 8) {
            steadyAt = kmh
            steadyFor = 0.0
            return
        }
        steadyFor += dt
        steadyAt += (kmh - steadyAt) * (1 - exp(-dt / 20))
        // The first one shows soon. After that a new speed has to last.
        if (steadyFor < (if (kept.isNaN()) 12 else 45)) return
        val over = (kmh - lim).coerceAtMost(60.0)
        kept = if (kept.isNaN()) over else kept + (over - kept) * (1 - exp(-dt / 120))
    }

    /** When the truck gets to a stop or the destination, at the pace it's been holding. [planned] when that isn't known. */
    fun etaOf(km: Double, planned: Long): Long = if (!paced()) planned else stopTimes().firstOrNull { abs(it.km - km) < .05 }?.mine ?: planned

    /** Seconds of driving to a spot ahead: the road's usual pace far off, the truck's own close by. */
    fun secTo(km: Double): Double {
        val r = trip?.route ?: return 0.0
        val d = (km - kmNow).coerceAtLeast(0.0)
        val usual = if (paced()) Pace.seconds(r, kmNow, km, Math.round(kept).toDouble()) else r.secAt(km) - r.secAt(kmNow)
        if (speed.isNaN() || speed < 25) return usual
        val own = d / speed * 3600
        val w = (1 - d / 3).coerceIn(0.0, 1.0)
        return usual * (1 - w) + own * w
    }

    /** Like [secTo], with the planned stops on the way there. */
    fun untilTurn(km: Double) = secTo(km) + (plan?.let { it.stops + it.waits }?.filter { it.km > kmNow + .1 && it.km < km }?.sumOf { it.minutes * 60 } ?: 0)

    /** Close to a turn, or in town: show the road itself instead of the whole trip. */
    fun closeUp(): Boolean {
        if (!guiding) return false
        val n = nextTurn() ?: return false
        return n.km - kmNow < 3 || secTo(n.km) < 120
    }

    private fun cues(kmh: Double) {
        if (!guiding) return
        val n = nextTurn() ?: return
        val d = n.km - kmNow
        if (n != cue) {
            val first = cue == null
            cue = n
            cueStage = 0
            if (d > 3 && !first) speak("Continue for ${Turns.spoken(d)}")
        }
        val sec = secTo(n.km)
        val stage = Turns.stage(d, sec, if (kmh.isNaN()) 0.0 else kmh)
        // Two turns in a row: there's only time to say the second one once.
        if (stage == 2 && cueStage == 0 && sec < 14) return
        if (stage > cueStage) {
            cueStage = stage
            speak(Turns.words(n, stage, d))
        }
    }

    private fun speak(s: String) {
        if (guide == Guide.VOICE) onSay?.invoke(s)
    }

    /** The driver's own stops that take time. Parking a little past the exact spot still counts as being there. */
    private fun own(t: Trip) = t.vias.filter { it.kind != StopKind.PASS }.map {
        val km = if (it.night && it.km <= kmNow && kmNow - it.km < NIGHT_KM) kmNow + 0.05 else it.km
        Own(km, it.name, it.lat, it.lon, t.offsetAt(it.km, now()), it.kind, settings.minutes(it.kind), Search.pumpBy(t.pois, it.lat, it.lon))
    }

    /** Where today's driving ends: the next night, or the destination. */
    fun dayEnd() = plan?.stops?.firstOrNull { it.night && it.km > kmNow }?.km ?: trip?.route?.totalKm ?: 0.0

    /** When the truck gets there, or to tonight's bed: [mine] at the pace it's holding, [limit] at the posted one. */
    class Arrivals(val mine: Long, val limit: Long, val km: Double)

    /**
     * Both arrivals with the planned stops in them. The truck is taken to stay as far over or under the limit
     * as it has been. Null until it has kept a pace on the highway.
     */
    fun arrivals(): Arrivals? {
        val to = dayEnd()
        return stopTimes().firstOrNull { it.km == to }?.let { Arrivals(it.mine ?: return null, it.limit, to) }
    }

    /** Both arrivals for whatever the arrival bar is showing. */
    fun barTimes(): Arrivals? {
        if (!barNext) return arrivals()
        val n = stopTimes().firstOrNull() ?: return null
        return Arrivals(n.mine ?: return null, n.limit, n.km)
    }

    /** One line of the stop list. [stop] is null for the destination. [mine] is null when only the planned time is known. */
    class StopTime(val stop: Stop?, val km: Double, val mine: Long?, val limit: Long)

    /**
     * When the truck reaches each planned stop and the destination: at the pace it's been holding, and at the limit.
     * Before there is a pace there's only the planned time, which goes in [StopTime.limit].
     */
    fun stopTimes(): List<StopTime> {
        val r = trip?.route ?: return emptyList()
        val p = plan ?: return emptyList()
        val ahead: List<Stop?> = p.stops.filter { it.km > kmNow } + null
        val waits = p.waits.filter { it.km > kmNow }
        if (!paced())
            return ahead.map { StopTime(it, it?.km ?: r.totalKm, null, it?.eta ?: p.arrival) }
        val over = Math.round(kept).toDouble()
        val today = dayEnd()
        var more = pace?.takeIf { !it.whatIf && abs(it.overKmh - over) < 8 }?.let { it.extraStops * settings.fuelMin * 60L } ?: 0
        var at = kmNow
        var mine = now().toDouble()
        var limit = mine
        return ahead.map { s ->
            val km = s?.km ?: r.totalKm
            mine += Pace.seconds(r, at, km, over)
            limit += Pace.seconds(r, at, km, 0.0)
            // A fill-up on the way that has no station yet.
            waits.filter { it.km >= at && it.km < km }.sumOf { it.minutes * 60 }.let {
                mine += it
                limit += it
            }
            at = km
            // Where an extra fill would be isn't planned, so it counts at the end of the day.
            if (km >= today) {
                mine += more
                more = 0
            }
            val line = StopTime(s, km, mine.toLong(), limit.toLong())
            if (s != null) {
                // Arriving early for the night doesn't move the morning's start.
                val leave = (s.eta + s.minutes * 60L).toDouble()
                mine = if (s.night) maxOf(mine, leave) else mine + s.minutes * 60
                limit = if (s.night) maxOf(limit, leave) else limit + s.minutes * 60
            }
            line
        }
    }

    fun refreshWx() {
        val id = job
        lastWxTry = now()
        io.execute {
            runCatching { loadWx(id) }
            loadRoads(id)
        }
    }

    private fun checkAlerts() {
        val t = trip ?: return
        val p = plan ?: return
        val next = p.stops.firstOrNull { it.km > kmNow }
        if (next != null) {
            val away = next.km - kmNow
            val where = listOf(next.name, next.town).filter { it.isNotEmpty() }.joinToString(", ")
            val at = LatLon(next.lat, next.lon)
            if (next.fuel && away <= 20 && kmNow - lastFuelAlertKm > 40) {
                lastFuelAlertKm = kmNow
                val after = t.pois.filter { it.fuel && it.km > next.km + 3 }.minByOrNull { it.km }
                val more = after?.let { " Next fuel is ${(it.km - next.km).toInt()} km past it." } ?: ""
                if (!next.real) onAlert?.invoke(Alert(1, "Fill up at the next chance", "No station is mapped before you reach your reserve. About ${fuelPct()?.toInt()}% left.", R.drawable.ic_fuel, null))
                else onAlert?.invoke(Alert(1, "Fuel in ${away.toInt().coerceAtLeast(1)} km", "$where. About ${fuelPct()?.toInt()}% left.$more", R.drawable.ic_fuel, at))
                if (next.rest) lastBreakAlert = sinceBreakSec
            } else if (next.rest && !next.fuel && (next.real || next.town.isNotEmpty()) && away <= 20 && sinceBreakSec - lastBreakAlert > 1800) {
                onAlert?.invoke(Alert(2, "${next.own?.label ?: "Break"} in ${away.toInt().coerceAtLeast(1)} km", if (sinceBreakSec < 1200) "$where." else "$where. ${hm(sinceBreakSec)} since the last one.", R.drawable.ic_cup, at))
                lastBreakAlert = sinceBreakSec
            }
        }
        val due = settings.breakEveryMin * 60.0
        val pushing = t.skips.any { it.rest && it.km - kmNow in 0.0..Planner.SKIP_KM }
        // No need to ask when a stop is coming up anyway.
        val soon = !settings.autoBreaks && next != null && next.km - kmNow < 40
        val again = if (settings.autoBreaks) 1800.0 else settings.askAgainMin * 60.0
        if (!pushing && !soon && (settings.autoBreaks || settings.askRest) && sinceBreakSec > due && sinceBreakSec - lastBreakAlert > again) {
            lastBreakAlert = sinceBreakSec
            if (settings.autoBreaks) onAlert?.invoke(Alert(2, "Time for a break", "${hm(sinceBreakSec)} since the last one you took or skipped.", R.drawable.ic_cup, null))
            else {
                val a = Alert(2, "How are you doing?", "${hm(sinceBreakSec)} since your last break. Want a rest soon?", R.drawable.ic_cup, null, ask = true)
                (onAsk ?: onAlert)?.invoke(a)
                if (guide == Guide.VOICE && !held) onSay?.invoke("How are you doing? You've been driving for ${spoken(sinceBreakSec)}.")
            }
        }
        // The map has its own warning. Behind another app, it goes out as a reminder.
        val low = Fuel.warning(this)
        val level = if (low == null) 0 else if (low.urgent) 2 else 1
        if (level > fuelTold && onAsk == null) onAlert?.invoke(Alert(1, low!!.title, low.text, R.drawable.ic_fuel, null))
        fuelTold = level
        for (r in t.report?.roads ?: emptyList()) {
            val away = r.from - kmNow
            if (r.risk == Risk.OK || r.to < kmNow || away > (if (r.risk == Risk.SEVERE) 200 else 40)) continue
            // Named by its words and rough place, so a refresh doesn't repeat it but a change does.
            if (!alerted.add("road${r.title}${(r.from / 60).toInt()}")) continue
            onAlert?.invoke(Alert(4, "${Ahead.roadTitle(r)} ${if (away < 2) "here" else "in ${away.toInt()} km"}", Ahead.roadText(this, r), R.drawable.ic_warn, null))
            break
        }
        val hereRisk = t.wxNear(kmNow)?.at(now())?.risk ?: Risk.OK
        for (w in t.wx) {
            if (w.km < kmNow + 5 || w.km > kmNow + 90) continue
            val x = w.at(p.etaAt(w.km)) ?: continue
            if (x.risk > hereRisk && alerted.add("wx${x.label}${(w.km / 150).toInt()}")) {
                onAlert?.invoke(Alert(3, "${x.label} ahead", "Near ${w.name} in ${(w.km - kmNow).toInt()} km, ${x.temp}, gusts ${x.gustKmh.toInt()} km/h.", R.drawable.ic_cloud, null))
                break
            }
        }
    }

    // ---- saving ----

    private val file get() = File(app.filesDir, "trip.json")
    private val prefs get() = app.getSharedPreferences("trip", Context.MODE_PRIVATE)

    private fun save(light: Boolean = false) {
        prefs.edit()
            .putString("live", JSONObject().put("driving", driving).put("km", kmNow)
                .put("fuel", if (fuelL.isNaN()) -1.0 else fuelL).put("since", sinceBreakSec).put("at", now())
                .put("gained", gainedSec).put("kept", if (kept.isNaN()) JSONObject.NULL else kept).put("burned", burnedL).put("versus", Versus.json())
                .put("guide", guide.name).put("trackUp", trackUp).put("look", look.name).put("theme", theme.name).put("barNext", barNext).put("cluster", clusterInfo).put("start", startPct).put("truckAt", truckAt).put("setAt", fuelSetAt).put("begun", begun).toString())
            .apply()
        if (light) return
        keep()
        prefs.edit()
            .putString("settings", JSONObject().put("v", 2).put("tank", settings.tankL).put("per100", settings.per100)
                .put("reserve", settings.reservePct).put("price", settings.price)
                .put("auto", settings.autoBreaks).put("every", settings.breakEveryMin).put("break", settings.breakMin).put("fuelMin", settings.fuelMin)
                .put("fast", settings.fastMin).put("meal", settings.mealMin)
                .put("autoFuel", settings.autoFuel).put("ask", settings.askRest).put("again", settings.askAgainMin).put("warn", settings.fuelWarnPct).toString())
            .putString("drives", Versus.drivesJson())
            .putString("sask", saskKey)
            .putString("saved", JSONArray(saved.map { it.json() }).toString())
            .apply()
        val t = trip
        val f = file
        // As it was before setting off: later the road starts wherever the truck was.
        val own = if (t != null && !begun && saved.any { it.id == t.id }) roadFile(t.id) else null
        disk.execute {
            runCatching {
                if (t == null) f.delete() else {
                    val s = TripJson.write(t).toString()
                    for (to in listOfNotNull(f, own)) {
                        val tmp = File(to.path + ".tmp")
                        tmp.writeText(s)
                        tmp.renameTo(to)
                    }
                }
            }
        }
    }

    private fun load() {
        saskKey = prefs.getString("sask", "") ?: ""
        homeZone = prefs.getString("home", null) ?: homeZone
        Roads.key = saskKey
        var grown = 1.0
        runCatching {
            val s = JSONObject(prefs.getString("settings", null) ?: return@runCatching)
            var tank = s.getDouble("tank")
            // Builds before the tank size was known saved a guess of 87 L.
            if (s.optInt("v", 1) < 2 && tank == 87.0) {
                tank = Settings().tankL
                grown = tank / 87
            }
            settings = Settings(tank, s.getDouble("per100"), s.getDouble("reserve"), s.getDouble("price"),
                s.getInt("every"), s.getInt("break"), s.getInt("fuelMin"), s.optInt("fast", 20), s.optInt("meal", 60), s.optBoolean("auto", false),
                s.optBoolean("autoFuel", false), s.optBoolean("ask", true), s.optInt("again", 30), s.optDouble("warn", 30.0))
        }
        runCatching {
            val s = prefs.getString("saved", null)
            // Older versions only kept the last few destinations.
            val a = JSONArray(s ?: prefs.getString("recents", "[]"))
            saved = (0 until a.length()).map { i -> a.getJSONObject(i).let { if (s != null) Saved.of(it) else Saved(a.length() - i.toLong(), "", placeOf(it)) } }
        }
        val known = saved.map { "${it.id}.json" }.toSet()
        disk.execute { runCatching { File(app.filesDir, "trips").listFiles()?.forEach { if (it.name !in known) it.delete() } } }
        runCatching { Versus.readDrives(prefs.getString("drives", null)) }
        runCatching { if (file.exists()) trip = TripJson.read(JSONObject(file.readText())) }
        trip = trip?.let { t -> if (t.id != 0L) t else t.copy(id = saved.firstOrNull { it.dest == t.dest }?.id ?: newId()) }
        runCatching {
            val l = JSONObject(prefs.getString("live", null) ?: return@runCatching)
            l.getDouble("fuel").let { if (it >= 0) fuelL = it * grown }
            startPct = l.optDouble("start", 100.0)
            guide = Guide.entries.firstOrNull { it.name == l.optString("guide") } ?: Guide.VOICE
            barNext = l.optBoolean("barNext")
            clusterInfo = l.optBoolean("cluster", true)
            theme = com.jason.roadtrip.render.Theme.entries.firstOrNull { it.name == l.optString("theme") } ?: com.jason.roadtrip.render.Theme.STANDARD
            look = Look.entries.firstOrNull { it.name == l.optString("look") } ?: Look.AUTO
            trackUp = l.optBoolean("trackUp", true)
            truckAt = l.optLong("truckAt")
            fuelSetAt = l.optLong("setAt")
            // Pick a drive back up only if it was running recently.
            val age = now() - l.getLong("at")
            if (trip != null && age < 48 * 3600) {
                driving = l.getBoolean("driving") && age < 6 * 3600
                kmNow = l.getDouble("km")
                sinceBreakSec = l.getDouble("since")
                gainedSec = l.optDouble("gained", 0.0)
                burnedL = l.optDouble("burned", 0.0)
                // Still going after an update or a restart.
                if (driving) Versus.read(l.optJSONObject("versus"))
                if (driving && age < 1800) kept = l.optDouble("kept", Double.NaN)
            }
            begun = l.optBoolean("begun", driving || kmNow >= 1)
        }
        // A trip that was open when an older version was replaced has no road of its own yet.
        trip?.takeIf { t -> !begun && saved.any { it.id == t.id } && !roadFile(t.id).exists() }?.let { t ->
            disk.execute { runCatching { roadFile(t.id).writeText(TripJson.write(t).toString()) } }
        }
        replan()
    }

    /** Test hook: puts a ready-made trip in place without the network. */
    internal fun setForTest(t: Trip?, s: Settings, fuel: Double, km: Double, drive: Boolean, at: LatLon?, kmh: Double, head: Double = heading, top: Boolean = false) {
        heading = head
        job++
        opening = null
        rerouting = false
        filling = false
        editing = false
        begun = drive
        // Only the test of this one may ask for anything.
        topping = !top
        topAt = 0
        topWait = 30
        past.clear()
        settings = s
        trip = t
        fuelL = fuel
        kmNow = km
        driving = drive
        here = at
        speed = kmh
        // As if it had been going like this for a while.
        kept = (kmh - (t?.route?.limitAt(km) ?: Double.NaN)).takeIf { drive && kmh >= 50 && t!!.route.limitAt(km) >= 80 } ?: Double.NaN
        steadyAt = Double.NaN
        busy = null
        error = null
        sinceBreakSec = 0.0
        gainedSec = 0.0
        burnedL = 0.0
        startPct = 100.0
        fuelTold = 0
        lastBreakAlert = NEVER
        Versus.clear()
        fuelFromTruck = false
        truckAt = 0
        fuelSetAt = 0
        usedL = 0.0
        usedLog.clear()
        busy = null
        rerouting = false
        filling = false
        lastReroute = 0
        guide = Guide.VOICE
        held = false
        cue = null
        replan()
        pace = t?.let { Pace.of(it.route, km, kmh, it.route.limitAt(km), fuel, s, dayEnd()) }
        changed()
    }

    // ---- time zones ----

    /** The zone the driver's own clock is in. */
    var homeZone = "America/Winnipeg"; private set

    fun setHome(zone: String) {
        homeZone = zone
        prefs.edit().putString("home", zone).apply()
        changed()
    }

    /** The zone the truck is in right now. */
    fun zoneHere(): String = here?.let { Zones.at(it) } ?: (if (driving) trip?.zoneAt(kmNow) else null) ?: java.util.TimeZone.getDefault().id

    fun offsetHere(at: Long = now()): Int = Zones.offset(zoneHere(), at) ?: java.util.TimeZone.getDefault().getOffset(at * 1000).div(1000)

    class Clocks(val here: String, val home: String)

    /** Both clocks with their zones, or null while they agree. */
    fun clocks(): Clocks? {
        val at = now()
        val home = Zones.offset(homeZone, at) ?: return null
        val off = offsetHere(at)
        if (home == off) return null
        return Clocks("${time(at, off)} ${Zones.short(zoneHere(), at)}", "${time(at, home)} ${Zones.short(homeZone, at)}")
    }

    /** Local time [km] along the trip. It says which zone when that isn't the time where the truck is now. */
    fun timeAt(epoch: Long, km: Double): String {
        val t = trip ?: return time(epoch, offsetHere(epoch))
        val off = t.offsetAt(km, epoch)
        val zone = t.zoneAt(km)
        return time(epoch, off) + if (off == offsetHere(epoch)) "" else " " + (if (zone == null) Zones.utc(off) else Zones.short(zone, epoch))
    }

    // ---- wording ----

    private val clock = DateTimeFormatter.ofPattern("h:mm a", Locale.CANADA)
    private val dayClock = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.CANADA)

    /** Local time at a place that is [offset] seconds from UTC, with the day when it isn't today. */
    fun time(epoch: Long, offset: Int): String {
        val z = ZoneOffset.ofTotalSeconds(offset)
        val t = Instant.ofEpochSecond(epoch).atOffset(z)
        val today = Instant.ofEpochSecond(now()).atOffset(z).toLocalDate()
        return t.format(if (t.toLocalDate() == today) clock else dayClock).replace("a.m.", "AM").replace("p.m.", "PM").replace(". ", " ")
    }

    /** Time to a turn: seconds in the last minute, then minutes. */
    fun away(sec: Double) = if (sec < 55) "${(Math.round(sec / 5) * 5).coerceAtLeast(5)} sec" else hm(sec)

    fun hm(sec: Double): String {
        val m = Math.round(sec / 60).toInt()
        return if (m < 60) "$m min" else if (m % 60 == 0) "${m / 60} h" else "${m / 60} h ${m % 60} min"
    }

    fun money(v: Double) = String.format(Locale.US, "$%.2f", v)
}

internal fun placeJson(p: Place): JSONObject =
    JSONObject().put("name", p.name).put("detail", p.detail).put("lat", p.lat).put("lon", p.lon)

internal fun placeOf(o: JSONObject) =
    Place(o.getString("name"), o.optString("detail"), o.getDouble("lat"), o.getDouble("lon"))

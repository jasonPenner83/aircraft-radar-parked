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
import kotlin.math.exp

/** A point the driver asked to go through: a [stop] they added, or just a point that shapes the route. */
data class Via(val name: String, val lat: Double, val lon: Double, val stop: Boolean, val km: Double = 0.0, val kind: StopKind = StopKind.PASS) {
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
) {
    fun copy(
        pois: List<Poi> = this.pois, towns: List<Town> = this.towns, wx: List<WxPoint> = this.wx,
        wxAt: Long = this.wxAt, gaps: List<String> = this.gaps, departEpoch: Long = this.departEpoch,
        vias: List<Via> = this.vias, arriveBy: Long = this.arriveBy, skips: List<Skip> = this.skips,
        report: RoadReport? = this.report,
    ) = Trip(dest, departEpoch, route, pois, towns, wx, wxAt, gaps, vias, arriveBy, skips, report)

    fun wxNear(km: Double) = wx.minByOrNull { kotlin.math.abs(it.km - km) }
    fun offsetAt(km: Double): Int =
        wxNear(km)?.utcOffsetSec ?: java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()).div(1000)
}

/** A reminder to put in front of the driver. */
class Alert(val id: Int, val title: String, val text: String, val icon: Int, val nav: LatLon?)

/**
 * Holds the trip, follows the truck along it, and works out what's ahead. Shared by the phone
 * screen, the car screen and the background service. State changes happen on the main thread;
 * network work happens on one background thread.
 */
@SuppressLint("StaticFieldLeak") // holds the application context only
object TripEngine {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    /** New routes on their own thread: one can't wait behind a slow weather or station lookup. */
    private val roads = Executors.newSingleThreadExecutor()
    private var rerouting = false
    /** Weather, stations or limits are still being looked up for this trip. */
    private var filling = false
    private val listeners = LinkedHashSet<() -> Unit>()
    private lateinit var app: Context
    private var job = 0

    var settings = Settings(); private set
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
    var recents: List<Place> = emptyList(); private set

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

    private var lastFix: Location? = null
    private var stoppedSec = 0.0
    private var offSince = 0L
    private var lastReroute = 0L
    private var lastPlan = 0L
    private var lastWxTry = 0L
    private val alerted = HashSet<String>()
    private var lastBreakAlert = NEVER
    private var lastFuelAlertKm = NEVER

    private const val NEVER = -1e9
    private const val NIGHT_KM = 15.0

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        load()
    }

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() = listeners.toList().forEach { it() }

    /** Seconds since 1970. Tests swap the clock to run a whole drive at once. */
    internal var wallClock: () -> Long = { System.currentTimeMillis() / 1000 }
    fun now() = wallClock()

    // ---- planning ----

    /** Plans from [from] (or the phone's location) through [vias] to [dest]. [depart] 0 = leaving now. */
    fun planTrip(dest: Place, depart: Long = 0, from: LatLon? = null, vias: List<Via> = emptyList(), arriveBy: Long = 0) {
        val start = from ?: here ?: lastKnown()
        if (start == null) {
            error = "Your location isn't known yet. Allow location and try again."
            changed()
            return
        }
        val id = ++job
        error = null
        busy = "Finding the route to ${dest.name}"
        rerouting = false
        changed()
        io.execute {
            try {
                val route = router(listOf(start) + vias.map { LatLon(it.lat, it.lon) } + LatLon(dest.lat, dest.lon), Double.NaN)
                var at = 0.0
                val keep = trip?.takeIf { it.dest == dest }?.skips ?: emptyList()
                sync(id) {
                    if (!driving) {
                        gainedSec = 0.0
                        burnedL = 0.0
                    }
                    alerted.clear()
                    lastFuelAlertKm = NEVER
                    trip = Trip(dest, if (depart > 0) depart else now(), route, vias = place(route, vias), arriveBy = arriveBy, skips = place(route, keep))
                    kmNow = 0.0
                    if (fuelL.isNaN()) fuelL = settings.tankL
                    recents = (listOf(dest) + recents.filter { it.name != dest.name || it.detail != dest.detail }).take(8)
                    replan()
                    busy = "Checking the weather on the way"
                    save()
                }
                fill(id, route)
            } catch (e: Exception) {
                post(id) {
                    busy = null
                    error = e.message ?: "Planning failed"
                }
            }
        }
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
        val n = Router.loadLimits(route) { post(id) { } }
        post(id) {
            if (n == 0) trip = trip?.copy(gaps = gaps + "Speed limits didn't load, so the pace meter is off.")
            busy = null
            filling = false
            save()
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

    private fun replan() {
        val t = trip ?: return
        val start = if (driving) now() else maxOf(t.departEpoch, now())
        val fuel = if (later()) settings.tankL * startPct / 100 else if (fuelL.isNaN()) settings.tankL else fuelL
        plan = Planner.plan(t.route, t.pois, t.towns, kmNow, start, fuel, sinceBreakSec, settings,
            own(t), t.arriveBy, t.skips)
        lastPlan = now()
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
        trip = trip?.let { t -> t.copy(vias = t.vias.map { if (it.lat == at.lat && it.lon == at.lon) it.copy(kind = kind) else it }) }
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

    /** Runs the route right up to a planned stop, which becomes the driver's own. */
    fun guideTo(s: Stop) = addStop(Place(s.name, s.town, s.lat, s.lon), if (s.fuel) StopKind.FUEL else StopKind.BREAK)

    /** Adds a stop where it lengthens the trip least, and plans the route again. */
    fun addStop(p: Place, kind: StopKind = StopKind.PASS) {
        val t = trip ?: return
        val from = here ?: t.route.pts.first()
        val left = t.vias.filter { it.km > kmNow }
        val line = listOf(from) + left.map { LatLon(it.lat, it.lon) } + LatLon(t.dest.lat, t.dest.lon)
        val new = LatLon(p.lat, p.lon)
        val i = (0 until line.size - 1).minByOrNull { Geo.km(line[it], new) + Geo.km(new, line[it + 1]) - Geo.km(line[it], line[it + 1]) } ?: 0
        change(t, left.toMutableList().apply { add(i, Via(p.name, p.lat, p.lon, true, kind = kind)) })
    }

    /** How far the planned start is from the phone, before setting off. A big gap usually means a wrong start. */
    fun startGapKm(): Double {
        val t = trip ?: return 0.0
        val p = here ?: return 0.0
        return if (driving || kmNow > 1) 0.0 else Geo.km(p, t.route.pts.first())
    }

    /** Plans the same trip again from where the phone is. */
    fun startHere() {
        val t = trip ?: return
        planTrip(t.dest, t.departEpoch, null, t.vias, t.arriveBy)
    }

    fun removeStop(at: LatLon) {
        val t = trip ?: return
        change(t, t.vias.filter { it.km > kmNow && !(it.lat == at.lat && it.lon == at.lon) })
    }

    private fun change(t: Trip, vias: List<Via>) =
        // A trip planned from somewhere else keeps its own starting point until the drive begins.
        swap(t, if (driving || kmNow > 0) here ?: t.route.pointAt(kmNow) else t.route.pts.first(), vias, "Changing the route")

    /** Swapped out in tests, which have no network. */
    internal var router: (List<LatLon>, Double) -> Route = Router::route

    /** Gets a new route for the same trip and carries over what's still true of it. */
    private fun swap(t: Trip, from: LatLon, vias: List<Via>, why: String, dir: Double = Double.NaN) {
        val id = ++job
        val unfinished = filling
        rerouting = true
        error = null
        busy = why
        changed()
        roads.execute {
            val r = runCatching {
                val route = router(listOf(from) + vias.map { LatLon(it.lat, it.lon) } + LatLon(t.dest.lat, t.dest.lon), dir)
                val share = Carry.limits(t.route, route)
                // The same trip on the new road. Limits and stations stay unknown on the new part.
                share to Trip(
                    t.dest, t.departEpoch, route, Carry.pois(t.pois, route), Carry.towns(t.towns, t.route, route),
                    Carry.wx(t.wx, t.route, route), t.wxAt, t.gaps, place(route, vias), t.arriveBy, place(route, t.skips),
                    t.report?.on(t.route, route),
                )
            }
            sync(id) {
                busy = null
                rerouting = false
                r.onSuccess { (_, n) ->
                    trip = n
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
                }
            }
            val route = r.getOrNull()?.let { (share, n) -> if (share < .85 || unfinished) n.route else null } ?: if (unfinished) t.route else null
            if (route != null) io.execute { fill(id, route) }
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
        driving = true
        held = false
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
        save()
        changed()
    }

    fun clearTrip() {
        job++
        trip = null
        plan = null
        busy = null
        rerouting = false
        filling = false
        error = null
        driving = false
        pace = null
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
                swap(t, p, viasAhead(t.vias, kmNow, p), "Finding a new route", if (loc.hasBearing() && kmh > 15) loc.bearing.toDouble() else Double.NaN)
                if (guide == Guide.VOICE && !held) onSay?.invoke("Finding a new route")
                return
            }
        }

        // A stop of ten minutes counts as a break.
        if (dt in 0.0..600.0 && !kmh.isNaN()) {
            if (kmh < 4) {
                stoppedSec += dt
                if (stoppedSec >= 600) {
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
        val own = t.vias.filter { it.stop && it.km > kmNow + .015 && it.km < t.route.totalKm - .05 }
            .map { Turn(it.km, Move.STOP, "Arrive at ${it.name}", "", "You're at ${it.name}") }
        return (t.route.turns.filter { it.km > kmNow + .015 } + own).sortedBy { it.km }
    }

    fun nextTurn() = turnsAhead().firstOrNull()

    /** Seconds of driving to a spot ahead: the road's usual pace far off, the truck's own close by. */
    fun secTo(km: Double): Double {
        val r = trip?.route ?: return 0.0
        val d = (km - kmNow).coerceAtLeast(0.0)
        val usual = r.secAt(km) - r.secAt(kmNow)
        if (speed.isNaN() || speed < 25) return usual
        val own = d / speed * 3600
        val w = (1 - d / 10).coerceIn(0.0, 1.0)
        return usual * (1 - w) + own * w
    }

    /** Like [secTo], with the planned stops on the way there. */
    fun untilTurn(km: Double) = secTo(km) + (plan?.stops?.filter { it.km > kmNow + .1 && it.km < km }?.sumOf { it.minutes * 60 } ?: 0)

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
        Own(km, it.name, it.lat, it.lon, t.offsetAt(it.km), it.kind, settings.minutes(it.kind), Search.pumpBy(t.pois, it.lat, it.lon))
    }

    /** Where today's driving ends: the next night, or the destination. */
    fun dayEnd() = plan?.stops?.firstOrNull { it.night && it.km > kmNow }?.km ?: trip?.route?.totalKm ?: 0.0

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
                onAlert?.invoke(Alert(2, "${next.own?.label ?: "Break"} in ${away.toInt().coerceAtLeast(1)} km", "$where. ${hm(sinceBreakSec)} since the last one.", R.drawable.ic_cup, at))
                lastBreakAlert = sinceBreakSec
            }
        }
        val due = settings.breakEveryMin * 60.0
        val pushing = t.skips.any { it.rest && it.km - kmNow in 0.0..Planner.SKIP_KM }
        if (!pushing && sinceBreakSec > due && sinceBreakSec - lastBreakAlert > 1800) {
            lastBreakAlert = sinceBreakSec
            onAlert?.invoke(Alert(2, "Time for a break", "${hm(sinceBreakSec)} since the last one you took or skipped.", R.drawable.ic_cup, null))
        }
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
                .put("gained", gainedSec).put("burned", burnedL)
                .put("guide", guide.name).put("start", startPct).put("truckAt", truckAt).put("setAt", fuelSetAt).toString())
            .apply()
        if (light) return
        prefs.edit()
            .putString("settings", JSONObject().put("v", 2).put("tank", settings.tankL).put("per100", settings.per100)
                .put("reserve", settings.reservePct).put("price", settings.price)
                .put("every", settings.breakEveryMin).put("break", settings.breakMin).put("fuelMin", settings.fuelMin)
                .put("fast", settings.fastMin).put("meal", settings.mealMin).toString())
            .putString("sask", saskKey)
            .putString("recents", JSONArray(recents.map { placeJson(it) }).toString())
            .apply()
        val t = trip
        val f = file
        io.execute {
            runCatching {
                if (t == null) f.delete() else {
                    val tmp = File(f.path + ".tmp")
                    tmp.writeText(TripJson.write(t).toString())
                    tmp.renameTo(f)
                }
            }
        }
    }

    private fun load() {
        saskKey = prefs.getString("sask", "") ?: ""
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
                s.getInt("every"), s.getInt("break"), s.getInt("fuelMin"), s.optInt("fast", 20), s.optInt("meal", 60))
        }
        runCatching {
            val a = JSONArray(prefs.getString("recents", "[]"))
            recents = (0 until a.length()).map { placeOf(a.getJSONObject(it)) }
        }
        runCatching { if (file.exists()) trip = TripJson.read(JSONObject(file.readText())) }
        runCatching {
            val l = JSONObject(prefs.getString("live", null) ?: return@runCatching)
            l.getDouble("fuel").let { if (it >= 0) fuelL = it * grown }
            startPct = l.optDouble("start", 100.0)
            guide = Guide.entries.firstOrNull { it.name == l.optString("guide") } ?: Guide.VOICE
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
            }
        }
        replan()
    }

    /** Test hook: puts a ready-made trip in place without the network. */
    internal fun setForTest(t: Trip?, s: Settings, fuel: Double, km: Double, drive: Boolean, at: LatLon?, kmh: Double) {
        job++
        settings = s
        trip = t
        fuelL = fuel
        kmNow = km
        driving = drive
        here = at
        speed = kmh
        busy = null
        error = null
        sinceBreakSec = 0.0
        gainedSec = 0.0
        burnedL = 0.0
        startPct = 100.0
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

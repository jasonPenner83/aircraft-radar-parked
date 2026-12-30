package com.jason.roadtrip

import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Planner
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.net.Along
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.net.Router
import com.jason.roadtrip.net.Search
import java.util.concurrent.Executors

/** Looks for places along the road ahead: by name, or by what they are. Nothing needs to be planned there first. */
object Hunt {
    /** What to look for. With [tags] it's a kind of place, and otherwise a name. */
    class What(val name: String, val tags: List<String> = emptyList())

    val TYPES = listOf(What("Fast food", listOf("fast_food")), What("Restaurant", listOf("restaurant")), What("Coffee", listOf("cafe")))

    fun what(q: String) = TYPES.firstOrNull { it.name.equals(q.trim(), true) } ?: What(q.trim())

    /** Which part of the road ahead. [min] is a time from now. */
    enum class Where(val min: Int) { ROAD(0), M30(30), M60(60), M90(90), M120(120), STOP(0) }

    /** [addsMin] is what stopping there adds to the driving, null until it's looked up. */
    class Hit(val place: Place, val km: Double, val offKm: Double, val town: String, var addsMin: Double? = null) {
        val cost get() = addsMin ?: (offKm * 2)
        fun offText() = when {
            addsMin == null -> if (offKm < .3) "by the road" else "${com.jason.roadtrip.core.Turns.distance(offKm)} off"
            addsMin!! < 1 -> "adds under 1 min"
            else -> "adds ${Math.round(addsMin!!)} min"
        }

        /** "A&W, Regina". */
        fun title() = if (town.isEmpty() || place.name.contains(town)) place.name else "${place.name}, $town"

        /** The street, to tell two in one town apart. */
        fun street() = place.detail.substringBefore(", ").takeIf { it != town && it.isNotEmpty() } ?: ""
    }

    /** How far ahead a name is looked for. There are too many restaurants for that, so a kind stops earlier. */
    private const val NAME_KM = 600.0
    private const val KIND_KM = 320.0
    private const val STOP_KM = 20.0
    /** Farther from the road than this isn't on the way. */
    private const val OFF_KM = 12.0
    /** How many get their detour looked up for one list. */
    private const val MOST = 20

    /** The next stop, or a town the driver goes past, or the end: a place to look around, with its name. */
    fun anchor(e: TripEngine): Pair<Double, String>? {
        val t = e.trip ?: return null
        val via = t.vias.firstOrNull { it.stop && it.km > e.kmNow + 1 }?.let { it.km to it.name }
        val own = e.plan?.stops?.firstOrNull { it.km > e.kmNow + 1 }?.let { it.km to it.town.ifEmpty { it.name } }
        val (km, name) = listOfNotNull(via, own).minByOrNull { it.first } ?: (t.route.totalKm to t.dest.name)
        return km to (if (t.towns.any { it.name == name }) name else Planner.townNear(t.towns, km).ifEmpty { name })
    }

    fun label(e: TripEngine, w: Where) = when (w) {
        Where.ROAD -> "Along the route"
        Where.STOP -> "Near ${anchor(e)?.second ?: "the next stop"}"
        else -> "In ${TripEngine.hm(w.min * 60.0)}"
    }

    /** When the truck gets to [km], stops on the way included. */
    fun eta(e: TripEngine, km: Double): Long = if (e.driving) e.now() + e.untilTurn(km).toLong() else e.plan?.etaAt(km) ?: e.now()

    private fun minutes(e: TripEngine, km: Double) = (eta(e, km) - (if (e.driving) e.now() else e.plan?.startEpoch ?: e.now())) / 60.0

    /** The stretches of road to look along. */
    private fun ranges(e: TripEngine, w: What): List<Pair<Double, Double>> {
        val end = e.trip!!.route.totalKm
        val far = minOf(end, e.kmNow + if (w.tags.isEmpty()) NAME_KM else KIND_KM)
        val stop = anchor(e)?.first
        return listOfNotNull((e.kmNow + .5) to far, stop?.takeIf { it > far }?.let { maxOf(far, it - STOP_KM) to minOf(end, it + STOP_KM) })
    }

    /** Swapped out in tests, which have no network. */
    internal var fetch: (Route, List<Pair<Double, Double>>, What) -> List<Place> = { r, l, w -> Along.ahead(r, l, w.name, w.tags) }
    internal var detours: (LatLon, List<LatLon>, LatLon) -> List<Double?> = Router::detours

    /** Asks the network, so not on the main thread. */
    fun search(e: TripEngine, w: What): List<Hit> {
        val t = e.trip ?: return emptyList()
        val from = e.kmNow
        val l = ranges(e, w)
        return on(t, fetch(t.route, l, w), from).filter { h -> l.any { h.km >= it.first && h.km <= it.second } }
    }

    /** Puts places on the route. The same place can be on the map twice, as a building and as a dot. */
    private fun on(t: Trip, l: List<Place>, from: Double): List<Hit> {
        val out = ArrayList<Hit>()
        for (p in l) {
            val s = t.route.snap(LatLon(p.lat, p.lon), from)
            if (s.offKm > OFF_KM || s.km < from + .5) continue
            if (out.any { it.place.name == p.name && com.jason.roadtrip.core.Geo.km(it.place.lat, it.place.lon, p.lat, p.lon) < .15 }) continue
            val town = Planner.townNear(t.towns, s.km, 15.0)
            out += Hit(p, s.km, s.offKm, town)
        }
        return out.sortedBy { it.km }
    }

    /** The ones that count for a part of the road, before knowing the detours. */
    private fun part(e: TripEngine, all: List<Hit>, w: Where): List<Hit> {
        val ahead = all.filter { it.km > e.kmNow + .5 }
        val l = when (w) {
            Where.ROAD -> ahead
            Where.STOP -> anchor(e)?.first.let { at -> if (at == null) emptyList() else ahead.filter { Math.abs(it.km - at) <= STOP_KM } }
            else -> ahead.filter { Math.abs(minutes(e, it.km) - w.min) <= 30 }
        }
        if (l.size <= MOST) return l
        // A city can have more than fits. The ones closest to the road from every stretch of it go first.
        val piles = l.groupBy { (it.km / 10).toInt() }.values.map { g -> g.sortedBy { it.offKm } }
        return (0 until piles.maxOf { it.size }).flatMap { i -> piles.mapNotNull { it.getOrNull(i) } }.take(MOST)
    }

    /** The list for a part of the road, best first: the least detour, or the closest to the time asked for. */
    fun list(e: TripEngine, all: List<Hit>, w: Where): List<Hit> = part(e, all, w).let { l ->
        if (w.min == 0) l.sortedBy { it.cost }
        else l.map { it to Math.round(Math.abs(minutes(e, it.km) - w.min) / 10) }.sortedWith(compareBy({ it.second }, { it.first.cost })).map { it.first }
    }

    /** Looks up what the places for [w] add to the drive, in minutes. Asks the network, so not on the main thread. */
    fun measure(e: TripEngine, route: Route, all: List<Hit>, w: Where): Map<Hit, Double> {
        val out = HashMap<Hit, Double>()
        val l = part(e, all, w).filter { it.addsMin == null }.sortedBy { it.km }
        // Places close together share a question. The shared server refuses long distances.
        val groups = ArrayList<ArrayList<Hit>>()
        for (h in l) if (groups.isNotEmpty() && h.km - groups.last().first().km < 60) groups.last() += h else groups += arrayListOf(h)
        for ((i, g) in groups.withIndex()) {
            if (i > 0) pause()
            val a = route.pointAt(maxOf(e.kmNow, g.first().km - 8))
            val b = route.pointAt(minOf(route.totalKm, g.last().km + 8))
            val adds = runCatching { detours(a, g.map { LatLon(it.place.lat, it.place.lon) }, b) }
                .onFailure { android.util.Log.w("RoadTrip", "detours: ${it.message}") }.getOrNull() ?: continue
            g.forEachIndexed { k, h -> adds.getOrNull(k)?.let { out[h] = it } }
        }
        return out
    }

    internal var pause: () -> Unit = { Thread.sleep(1000) }

    // ---- the list on the truck screen ----

    private val io = Executors.newSingleThreadExecutor()
    var what: What? = null; private set
    var where = Where.ROAD; private set
    /** Null while looking. */
    var hits: List<Hit>? = null; private set
    var failed = false; private set
    /** True until the detours in the open list are known. */
    var measuring = false; private set
    private var route: Route? = null
    private var turn = 0

    /** Starts looking. The list fills by itself. */
    fun start(e: TripEngine, w: What) {
        what = w
        where = Where.ROAD
        hits = null
        failed = false
        val mine = ++turn
        route = e.trip?.route ?: return
        if (w.tags.isEmpty()) e.hunted(w.name)
        io.execute {
            if (mine != turn) return@execute
            val r = runCatching { search(e, w) }
            TripEngine.main.post {
                if (mine != turn) return@post
                failed = r.isFailure
                hits = r.getOrDefault(emptyList())
                settle(e)
            }
        }
        e.refresh()
    }

    fun again(e: TripEngine) = what?.let { start(e, it) }

    /** On to the next part of the road. */
    fun next(e: TripEngine) {
        where = Where.entries[(where.ordinal + 1) % Where.entries.size]
        settle(e)
    }

    private fun settle(e: TripEngine) {
        val all = hits ?: return
        val r = route ?: return
        val w = where
        val mine = turn
        sortedAt = 0
        measuring = part(e, all, w).any { it.addsMin == null }
        e.refresh()
        if (measuring) io.execute {
            if (mine != turn || w != where) return@execute
            val adds = runCatching { measure(e, r, all, w) }.getOrDefault(emptyMap())
            TripEngine.main.post {
                for ((h, m) in adds) h.addsMin = m
                sortedAt = 0
                if (mine != turn || w != where) return@post
                measuring = false
                e.refresh()
            }
        }
    }

    private var sorted: List<Hit> = emptyList()
    private var sortedAt = 0L

    /** What the open list shows. After a new route the places are put on that one. */
    fun shown(e: TripEngine): List<Hit> {
        val t = e.trip ?: return emptyList()
        var l = hits ?: return emptyList()
        if (t.route !== route) {
            val adds = l.associate { it.place to it.addsMin }
            l = on(t, l.map { it.place }, e.kmNow).onEach { it.addsMin = adds[it.place] }
            hits = l
            route = t.route
            sortedAt = 0
        }
        // This is asked for with every frame, and the order hardly changes.
        val now = android.os.SystemClock.elapsedRealtime()
        if (sortedAt == 0L || now - sortedAt > 5000) {
            sorted = list(e, l, where)
            sortedAt = now
        }
        return sorted
    }

    /** Puts a place in the trip. */
    fun take(e: TripEngine, h: Hit) = e.addStop(h.place, Search.kindOf(h.place))
}

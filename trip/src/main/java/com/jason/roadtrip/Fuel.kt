package com.jason.roadtrip

import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Planner
import com.jason.roadtrip.core.Poi
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.net.Router
import java.util.concurrent.Executors

/** What's in the tank against what's ahead: when to warn, which stations are in reach, and whether it lasts to the end. */
object Fuel {
    /** [leftPct] is what's in the tank on getting there, below zero when it doesn't last. [addsMin] is null until it's looked up. */
    class Station(val place: Place, val km: Double, val offKm: Double, val leftPct: Double, val addsMin: Double?) {
        val inReach get() = leftPct >= EMPTY
        fun offText() = if (addsMin == null) (if (offKm < .3) "by the road" else "${com.jason.roadtrip.core.Turns.distance(offKm)} off")
            else if (addsMin < 1) "adds under 1 min" else "adds ${Math.round(addsMin)} min"
    }

    /** The warning on the map. [urgent] from the reserve down, or when the last station in reach is close. */
    class Warning(val title: String, val text: String, val urgent: Boolean)

    /** The last few percent aren't worth counting on. */
    private const val EMPTY = 3.0
    /** From how far out the last station in reach gets a warning of its own. */
    private const val LAST_KM = 40.0

    private val io = Executors.newSingleThreadExecutor()
    private val adds = HashMap<LatLon, Double>()
    private var askedAt = 0L
    /** Swapped out in tests, which have no network. */
    internal var detours: (LatLon, List<LatLon>, LatLon) -> List<Double?> = Router::detours

    /** Litres per km at the pace the truck has been keeping, never less than the figure from Settings. */
    private fun rate(e: TripEngine): Double {
        val lim = e.trip?.route?.limitAt(e.kmNow) ?: Double.NaN
        val v = (if (lim.isNaN() || lim < 80) 100.0 else lim) + (if (e.kept.isNaN()) 0.0 else e.kept)
        return e.settings.per100At(maxOf(v, 100.0)) / 100
    }

    private fun leftPct(e: TripEngine, km: Double) = (e.fuelL - (km - e.kmNow) * rate(e)) / e.settings.tankL * 100

    /** Percent left on arrival. Below zero when the tank doesn't last. */
    fun atEnd(e: TripEngine): Double? = e.trip?.let { if (e.fuelL.isNaN()) null else leftPct(e, it.route.totalKm) }

    /** How far short of the destination the tank runs dry. */
    private fun shortKm(e: TripEngine) = -(atEnd(e) ?: 0.0) / 100 * e.settings.tankL / rate(e)

    private fun ahead(e: TripEngine): List<Poi> {
        val t = e.trip ?: return emptyList()
        return e.spread(t.pois.filter { it.fuel && it.km > e.kmNow + 1 && it.km < t.route.totalKm })
    }

    /** Stations from here on: the ones in reach, or else the next few so it's clear how far they are. */
    fun stations(e: TripEngine): List<Station> {
        val t = e.trip ?: return emptyList()
        if (e.fuelL.isNaN()) return emptyList()
        val l = ahead(e).map {
            Station(Place(it.name, Planner.townNear(t.towns, it.km), it.lat, it.lon), it.km, it.offKm, leftPct(e, it.km), adds[LatLon(it.lat, it.lon)])
        }
        return l.filter { it.inReach }.ifEmpty { l.take(3) }.take(12)
    }

    /** The driver already picked a station the truck can get to. */
    private fun chosen(e: TripEngine) = e.plan?.stops?.any { it.own == StopKind.FUEL && it.km > e.kmNow && leftPct(e, it.km) >= 0 } == true

    fun warning(e: TripEngine): Warning? {
        val t = e.trip ?: return null
        val pct = e.fuelPct() ?: return null
        if (!e.driving || e.settings.autoFuel || chosen(e)) return null
        val end = atEnd(e) ?: return null
        val all = ahead(e)
        val reach = all.filter { leftPct(e, it.km) >= EMPTY }
        val last = if (end < EMPTY && reach.isNotEmpty() && reach.last().km - e.kmNow < LAST_KM) reach.last() else null
        if (pct > e.settings.fuelWarnPct && last == null) return null
        fun away(p: Poi) = "${Math.round(p.km - e.kmNow)} km"
        val text = if (last != null) "Last station in reach ${away(last)}"
            else if (end >= e.settings.reservePct) "Enough to reach ${t.dest.name}"
            else if (reach.isNotEmpty()) "Next station ${away(reach.first())}"
            else if (all.isEmpty()) "No stations mapped ahead" else "Next station ${away(all.first())}, out of reach"
        return Warning("Fuel ${Math.round(pct)}%", text, pct <= e.settings.reservePct || last != null || (end < EMPTY && reach.isEmpty()))
    }

    /** Whether the tank lasts, and how sure that is: 0 yes, 1 only into the reserve, 2 no. */
    fun verdict(e: TripEngine): Pair<String, Int> {
        val t = e.trip ?: return "" to 0
        val end = atEnd(e) ?: return "Fuel level not known" to 1
        val to = t.dest.name
        return if (end >= e.settings.reservePct) "$to: yes, about ${end.toInt()}% left" to 0
            else if (end >= EMPTY) "$to: only just, about ${end.toInt()}% left" to 1
            else "$to: about ${Math.round(shortKm(e).coerceAtLeast(1.0))} km short" to 2
    }

    /** Looks up what the next stations add to the drive, for the open list. */
    fun look(e: TripEngine) {
        val t = e.trip ?: return
        val want = stations(e).filter { it.addsMin == null }.take(6)
        if (want.isEmpty() || System.currentTimeMillis() - askedAt < 30_000) return
        askedAt = System.currentTimeMillis()
        val a = t.route.pointAt(maxOf(e.kmNow, want.first().km - 5))
        val b = t.route.pointAt(minOf(t.route.totalKm, want.last().km + 5))
        val l = want.map { LatLon(it.place.lat, it.place.lon) }
        io.execute {
            val r = runCatching { detours(a, l, b) }.getOrNull() ?: return@execute
            TripEngine.main.post {
                l.forEachIndexed { i, p -> r.getOrNull(i)?.let { adds[p] = it } }
                askedAt = 0
                e.refresh()
            }
        }
    }
}

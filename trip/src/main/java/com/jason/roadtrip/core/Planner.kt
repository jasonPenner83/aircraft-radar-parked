package com.jason.roadtrip.core

import kotlin.math.max
import kotlin.math.min

data class Settings(
    val tankL: Double = 136.0,
    val per100: Double = 13.0,
    val reservePct: Double = 20.0,
    val price: Double = 1.40,
    val breakEveryMin: Int = 120,
    val breakMin: Int = 15,
    val fuelMin: Int = 10,
    val fastMin: Int = 20,
    val mealMin: Int = 60,
    /** Puts a break in the plan every [breakEveryMin]. Without it, the app asks along the way instead. */
    val autoBreaks: Boolean = true,
    /** Puts fuel stops in the plan. Without it, the app warns at [fuelWarnPct] and the driver picks a station. */
    val autoFuel: Boolean = true,
    /** Asks how the driver is doing every [breakEveryMin]. */
    val askRest: Boolean = true,
    /** How long after "I'm good" to ask again. */
    val askAgainMin: Int = 30,
    val fuelWarnPct: Double = 30.0,
) {
    fun minutes(k: StopKind) = when (k) {
        StopKind.BREAK -> breakMin
        StopKind.FUEL -> fuelMin
        StopKind.FAST_FOOD -> fastMin
        StopKind.RESTAURANT -> mealMin
        else -> 0
    }

    val reserveL get() = tankL * reservePct / 100

    /** Fuel per 100 km at a steady speed. [per100] is taken as the figure for 100 km/h. */
    fun per100At(kmh: Double) = per100 * speedFactor(kmh)

    companion object {
        /**
         * Extra fuel for speed, from Natural Resources Canada's figure that 120 km/h burns about 20%
         * more than 100 km/h. Rolling drag is constant and air drag grows with the square of speed,
         * which that one figure pins down: (12000 + v²) / 22000. Held flat under 80 km/h.
         */
        fun speedFactor(kmh: Double): Double {
            val v = max(kmh, 80.0)
            return (12000 + v * v) / 22000
        }
    }
}

/** What a stop of the driver's own is for. [PASS] only shapes the route and takes no time. */
enum class StopKind(val label: String) {
    PASS("Pass through"), BREAK("Break"), FUEL("Gas"), FAST_FOOD("Fast food"), RESTAURANT("Restaurant"), NIGHT("Overnight")
}

/** Somewhere mapped next to the route. */
data class Poi(
    val km: Double,
    val offKm: Double,
    val lat: Double,
    val lon: Double,
    val name: String,
    val fuel: Boolean,
    val open24: Boolean,
)

data class Town(val km: Double, val offKm: Double, val name: String, val rank: Int)

data class Stop(
    val km: Double,
    val lat: Double,
    val lon: Double,
    val name: String,
    val town: String,
    val fuel: Boolean,
    val rest: Boolean,
    val eta: Long,
    val minutes: Int,
    /** Fuel left in the tank on arrival, in percent. */
    val arrivePct: Int,
    val litres: Double,
    val open24: Boolean,
    /** False when no station is mapped here, only the point where one is needed. */
    val real: Boolean,
    /** Set for a stop the driver added. For a night, [minutes] runs until the morning's start. */
    val own: StopKind? = null,
    /** The station to fill up at, when it's next door to a stop for something else. */
    val pump: String = "",
) {
    val night get() = own == StopKind.NIGHT
    val kind get() = own?.let { if (fuel && it != StopKind.FUEL) "${it.label} + fuel" else it.label } ?: if (fuel && rest) "Fuel + break" else if (fuel) "Fuel" else "Break"
}

/** A stop the driver wants. [offsetSec] is its time zone, for a sensible morning start after a night. */
data class Own(
    val km: Double, val name: String, val lat: Double, val lon: Double, val offsetSec: Int,
    val kind: StopKind = StopKind.NIGHT, val minutes: Int = 0,
    /** A gas station within a short walk or drive, or null. */
    val pump: String? = null,
)

/** A planned stop the driver doesn't want: [rest] skips a break there, [fuel] rules out that station. */
data class Skip(val km: Double, val lat: Double, val lon: Double, val rest: Boolean, val fuel: Boolean)

/** The plan from where the truck is now to the destination. */
class Itinerary(
    val route: Route,
    val fromKm: Double,
    val startEpoch: Long,
    val stops: List<Stop>,
    val fuelUsedL: Double,
    val arrivePct: Int,
    val warnings: List<String>,
    /** When you need to be there, or 0. */
    val arriveBy: Long = 0,
    /** Fill-ups the trip needs that the driver hasn't picked a station for. They take time but aren't stops yet. */
    val waits: List<Stop> = emptyList(),
) {
    /** Seconds to spare against [arriveBy]; negative means late. Null without a set time. */
    val spare get() = if (arriveBy > 0) arriveBy - arrival else null

    /** Latest start that still makes it with [Planner.CUSHION] in hand. Only for a trip without a night. */
    val leaveBy get() = if (arriveBy > 0 && stops.none { it.night }) arriveBy - Planner.CUSHION - (arrival - startEpoch) else null

    fun etaAt(km: Double): Long {
        val drive = route.secAt(km) - route.secAt(fromKm)
        return startEpoch + drive.toLong() + (stops + waits).filter { it.km < km }.sumOf { it.minutes * 60L }
    }

    val arrival get() = etaAt(route.totalKm)
    val stopMinutes get() = (stops + waits).filter { !it.night }.sumOf { it.minutes }
}

object Planner {
    private const val COMBINE_KM = 45.0
    private const val BREAK_EARLY_KM = 50.0
    private const val BREAK_LATE_KM = 15.0
    /** How far past a due break a skipped one can be and still stand in for it. */
    const val SKIP_KM = 60.0

    /** Time kept in hand when working back from an arrive-by time: half an hour for the unexpected. */
    const val CUSHION = 1800L
    private const val HOUR = 3600L

    /**
     * Plans the drive, split at each stop the driver chose. The last morning's start is worked back from [arriveBy]
     * when there is one (but no later than 10:00); other mornings start at 8:00 local time.
     */
    fun plan(
        route: Route,
        pois: List<Poi>,
        towns: List<Town>,
        fromKm: Double,
        startEpoch: Long,
        fuelL: Double,
        sinceBreakSec: Double,
        s: Settings,
        own: List<Own> = emptyList(),
        arriveBy: Long = 0,
        skips: List<Skip> = emptyList(),
    ): Itinerary {
        val stops = ArrayList<Stop>()
        val warnings = ArrayList<String>()
        val noBreak = skips.filter { it.rest }.map { it.km }.sorted()
        val noFuel = skips.filter { it.fuel }
        @Suppress("NAME_SHADOWING")
        val pois = pois.filter { p -> noFuel.none { it.lat == p.lat && it.lon == p.lon } }
        val ahead = own.filter { it.km > fromKm && it.km < route.totalKm }.sortedBy { it.km }
        val lastNight = ahead.indexOfLast { it.kind == StopKind.NIGHT }

        /** Drives from [from] through stops [k] and on, adding to [stops], and returns the last stretch. */
        fun run(from: Double, start: Long, fuel: Double, awake: Double, k: Int, stops: MutableList<Stop>, warnings: MutableList<String>): Leg {
            val n = ahead.getOrNull(k)
            // A station the driver picked may cut into the reserve: that's what it's for.
            val floor = if (!s.autoFuel && n?.kind == StopKind.FUEL) s.tankL * .03 else s.reserveL
            val day = leg(route, pois, towns, from, n?.km ?: route.totalKm, start, fuel, awake, s, noBreak, floor)
            stops += day.stops
            warnings += day.warnings
            if (n == null) return day
            val eta = day.end
            // Filling up next door to dinner or the hotel, when that gets there sooner than stopping for it later.
            val low = day.fuel / s.tankL < .75 && day.fuel - (route.totalKm - n.km) * s.per100 / 100 < s.reserveL
            fun rest(f: Double) = run(n.km, 0, f, if (n.minutes >= 10 || n.kind == StopKind.NIGHT) 0.0 else day.awake, k + 1, ArrayList(), ArrayList()).end
            val fill = n.kind == StopKind.FUEL || (n.pump != null && low &&
                rest(s.tankL) + (if (n.kind == StopKind.NIGHT) 0 else s.fuelMin * 60) <= rest(day.fuel))
            val tank = if (fill) s.tankL else day.fuel
            var go = eta + (n.minutes + if (fill && n.kind != StopKind.FUEL) s.fuelMin else 0) * 60L
            if (n.kind == StopKind.NIGHT) {
                go = morning(eta, n.offsetSec, 8)
                if (arriveBy > 0 && k == lastNight) {
                    val rest = run(n.km, 0, tank, 0.0, k + 1, ArrayList(), ArrayList()).end
                    go = min(arriveBy - CUSHION - rest, morning(eta, n.offsetSec, 10))
                    if (go < eta + HOUR) {
                        warnings += "There's no time to sleep in ${n.name} and still arrive by your set time. Leave earlier."
                        go = eta + 8 * HOUR
                    }
                }
                val asleep = go - eta
                if (asleep in HOUR until 8 * HOUR)
                    warnings += "Only ${asleep / HOUR} h ${asleep % HOUR / 60} min in ${n.name}. Leaving earlier gives you a longer night."
            }
            val minutes = ((go - eta) / 60).toInt()
            stops += Stop(
                n.km, n.lat, n.lon, n.name, "", fill, minutes >= 10, eta, minutes,
                (day.fuel / s.tankL * 100).toInt(), tank - day.fuel, false, true, own = n.kind,
                pump = if (fill) n.pump ?: "" else "",
            )
            return run(n.km, eta + minutes * 60L, tank, if (minutes >= 10) 0.0 else day.awake, k + 1, stops, warnings)
        }

        val last = run(fromKm, startEpoch, fuelL, sinceBreakSec, 0, stops, warnings)
        val waits = if (s.autoFuel) emptyList() else stops.filter { it.own == null && it.fuel && !it.rest }
        return Itinerary(
            route, fromKm, startEpoch, stops - waits.toSet(), (route.totalKm - fromKm) * s.per100 / 100,
            (last.fuel / s.tankL * 100).toInt(), warnings.distinct(), arriveBy, waits,
        )
    }

    /** The next [hour] o'clock local time that is at least six hours after [eta]. */
    private fun morning(eta: Long, offset: Int, hour: Int): Long {
        val t = eta + offset + 6 * HOUR
        val day = Math.floorDiv(t, 86400L) * 86400
        val at = day + hour * HOUR
        return (if (at >= t) at else at + 86400) - offset
    }

    private class Leg(val stops: List<Stop>, val warnings: List<String>, val fuel: Double, val end: Long, val awake: Double)

    /** Fuel and break stops for one stretch of driving. */
    private fun leg(
        route: Route,
        pois: List<Poi>,
        towns: List<Town>,
        fromKm: Double,
        end: Double,
        startEpoch: Long,
        fuelL: Double,
        sinceBreakSec: Double,
        s: Settings,
        noBreak: List<Double>,
        floorL: Double,
    ): Leg {
        val lPerKm = s.per100 / 100
        val stops = ArrayList<Stop>()
        val warnings = ArrayList<String>()
        val stations = pois.filter { it.fuel }.sortedBy { it.km }
        var pos = fromKm
        var fuel = fuelL
        var clock = startEpoch
        var awake = sinceBreakSec
        val breakSec = s.breakEveryMin * 60.0
        val skip = noBreak.filter { it > fromKm && it < end }.toMutableList()

        while (stops.size < 40) {
            // Keep offering the stop you're pulling up to; between planned stops, leave some road.
            val gap = if (stops.isEmpty()) 0.0 else 5.0
            val toReserve = pos + max(0.0, fuel - floorL) / lPerKm
            val toEmpty = pos + fuel / lPerKm
            val breakKm = route.kmAt(route.secAt(pos) + max(0.0, breakSec - awake))
            val needFuel = toReserve < end
            // Skip a break that would land in the last stretch of the drive.
            val needBreak = s.autoBreaks && route.secAt(end) - route.secAt(pos) > (breakSec - awake) + breakSec * 0.2
            if (!needFuel && !needBreak) break
            // A skipped break counts as taken: the clock to the next one starts from there.
            val skipped = if (needBreak) skip.firstOrNull { it > pos && it <= breakKm + SKIP_KM } else null
            if (skipped != null) {
                skip.remove(skipped)
                awake = route.secAt(pos) - route.secAt(skipped)
                continue
            }

            val breakTarget = if (needBreak) max(breakKm, pos + 1) else Double.MAX_VALUE
            val fuelTarget = if (needFuel) toReserve else Double.MAX_VALUE
            // Allow a short hop even when the plan starts at (or past) a limit.
            val target = min(min(breakTarget, fuelTarget), end)
            val fuelDrives = fuelTarget <= breakTarget + COMBINE_KM
            var poi: Poi?
            var town: Town? = null
            if (fuelDrives) {
                poi = pick(stations, pos, gap, max(target, pos + 15), clock, route)
                if (poi == null) {
                    // Nothing before the reserve: use the first station past it, if the tank can reach it.
                    poi = stations.firstOrNull { it.km > pos + 1 && it.km <= toEmpty && it.km < end }
                    val at = max(target, pos + 1)
                    if (poi != null) {
                        warnings += "Long gap: the next mapped fuel is ${poi.name}, which cuts into your reserve."
                    } else if (stations.isEmpty() || stations.none { it.km > pos + 1 }) {
                        if (warnings.none { it.startsWith("No mapped fuel") })
                            warnings += "No mapped fuel past km ${(pos - fromKm).toInt()}. You need a fill-up by km ${(at - fromKm).toInt()}."
                    } else {
                        warnings += "No mapped fuel in range after km ${(pos - fromKm).toInt()}. Fill up before then."
                    }
                }
            } else {
                // A few minutes past the interval is fine if it means a real place to stop, and once a
                // break is overdue the next place up the road is the answer.
                val late = target + if (awake >= breakSec) 60.0 else BREAK_LATE_KM
                val near = pois.filter { it.km < end - 1 }
                poi = pick(near.filter { it.km >= target - BREAK_EARLY_KM }, pos, gap, late, clock, route, awake >= breakSec)
                if (poi == null) {
                    town = towns.filter {
                        it.rank <= 2 && it.offKm < 4 && it.km > pos + gap && it.km >= target - BREAK_EARLY_KM && it.km <= late
                    }.minByOrNull { Math.abs(it.km - target) + it.rank * 8 }
                }
                if (poi == null && town == null) poi = pick(near.filter { it.km >= target - 2 * BREAK_EARLY_KM }, pos, gap, target, clock, route)
            }

            val km = (poi?.km ?: town?.km ?: max(target, pos + 1)).coerceAtMost(end)
            if (km >= end - 1) break
            val drive = route.secAt(km) - route.secAt(pos)
            fuel = max(0.0, fuel - (km - pos) * lPerKm)
            awake += drive
            clock += drive.toLong()
            val pct = (fuel / s.tankL * 100).toInt()
            // Fill at any station stop where there's room and the tank won't make it to the end.
            val fill = (poi?.fuel == true || (poi == null && fuelDrives)) &&
                (fuelDrives || (pct < 50 && fuel - (end - km) * lPerKm < floorL))
            val rest = needBreak && (awake >= breakSec * 0.6 || !fill)
            val litres = if (fill) s.tankL - fuel else 0.0
            val minutes = if (fill && rest) max(s.breakMin, s.fuelMin) else if (fill) s.fuelMin else s.breakMin
            val p = poi?.let { LatLon(it.lat, it.lon) } ?: route.pointAt(km)
            stops += Stop(
                km, p.lat, p.lon,
                poi?.name ?: if (fill) "Fill up by here" else "Take a break",
                town?.name ?: townNear(towns, km), fill, rest, clock, minutes, pct, litres,
                poi?.open24 == true, poi != null,
            )
            if (fill) fuel = s.tankL
            if (rest) awake = 0.0
            clock += minutes * 60L
            pos = km
        }
        val left = max(0.0, fuel - (end - pos) * lPerKm)
        return Leg(stops, warnings, left, clock + (route.secAt(end) - route.secAt(pos)).toLong(),
            awake + route.secAt(end) - route.secAt(pos))
    }

    /** Best place in the last stretch before [target]: late, close to the road, open at night. */
    private fun pick(all: List<Poi>, pos: Double, gap: Double, target: Double, clock: Long, route: Route, soonest: Boolean = false): Poi? {
        val reach = all.filter { it.km > pos + gap && it.km <= target }
        if (reach.isEmpty()) return null
        if (soonest) return reach.minByOrNull { it.km + it.offKm * 6 }
        val latest = reach.maxOf { it.km }
        val night = { p: Poi ->
            val t = clock + (route.secAt(p.km) - route.secAt(pos)).toLong()
            // Solar time is close enough for "is it the middle of the night there".
            val h = Math.floorMod(t + (p.lon * 240).toLong(), 86400L) / 3600
            h >= 22 || h < 6
        }
        return reach.filter { it.km >= latest - COMBINE_KM }.minByOrNull {
            (latest - it.km) * 0.25 + it.offKm * 6 + (if (it.fuel) 0.0 else 3.0) +
                (if (night(it) && !it.open24) 6.0 else 0.0)
        }
    }

    /** Nearest named place to a spot on the route; bigger places win when they're about as close. */
    fun townNear(towns: List<Town>, km: Double, within: Double = 20.0): String =
        towns.filter { Math.abs(it.km - km) <= within }
            .minByOrNull { Math.abs(it.km - km) + it.offKm + it.rank * 4 }?.name ?: ""
}

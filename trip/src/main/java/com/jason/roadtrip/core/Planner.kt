package com.jason.roadtrip.core

import kotlin.math.max
import kotlin.math.min

data class Settings(
    val tankL: Double = 87.0,
    val per100: Double = 13.0,
    val reservePct: Double = 20.0,
    val price: Double = 1.40,
    val breakEveryMin: Int = 120,
    val breakMin: Int = 15,
    val fuelMin: Int = 10,
) {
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
) {
    val kind get() = if (fuel && rest) "Fuel + break" else if (fuel) "Fuel" else "Break"
}

/** The plan from where the truck is now to the destination. */
class Itinerary(
    val route: Route,
    val fromKm: Double,
    val startEpoch: Long,
    val stops: List<Stop>,
    val fuelUsedL: Double,
    val arrivePct: Int,
    val warnings: List<String>,
) {
    fun etaAt(km: Double): Long {
        val drive = route.secAt(km) - route.secAt(fromKm)
        val waits = stops.filter { it.km < km }.sumOf { it.minutes * 60L }
        return startEpoch + drive.toLong() + waits
    }

    val arrival get() = etaAt(route.totalKm)
    val stopMinutes get() = stops.sumOf { it.minutes }
}

object Planner {
    private const val COMBINE_KM = 45.0
    private const val BREAK_EARLY_KM = 50.0
    private const val BREAK_LATE_KM = 15.0

    fun plan(
        route: Route,
        pois: List<Poi>,
        towns: List<Town>,
        fromKm: Double,
        startEpoch: Long,
        fuelL: Double,
        sinceBreakSec: Double,
        s: Settings,
    ): Itinerary {
        val end = route.totalKm
        val lPerKm = s.per100 / 100
        val stops = ArrayList<Stop>()
        val warnings = ArrayList<String>()
        val stations = pois.filter { it.fuel }.sortedBy { it.km }
        var pos = fromKm
        var fuel = fuelL
        var clock = startEpoch
        var awake = sinceBreakSec
        val breakSec = s.breakEveryMin * 60.0

        while (stops.size < 40) {
            // Keep offering the stop you're pulling up to; between planned stops, leave some road.
            val gap = if (stops.isEmpty()) 0.0 else 5.0
            val toReserve = pos + max(0.0, fuel - s.reserveL) / lPerKm
            val toEmpty = pos + fuel / lPerKm
            val breakKm = route.kmAt(route.secAt(pos) + max(0.0, breakSec - awake))
            val needFuel = toReserve < end
            // Skip a break that would land in the last stretch of the drive.
            val needBreak = route.totalSec - route.secAt(pos) > (breakSec - awake) + breakSec * 0.2
            if (!needFuel && !needBreak) break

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
                (fuelDrives || (pct < 50 && fuel - (end - km) * lPerKm < s.reserveL))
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
        return Itinerary(
            route, fromKm, startEpoch, stops, (end - fromKm) * lPerKm,
            (left / s.tankL * 100).toInt(), warnings,
        )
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

package com.jason.roadtrip.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/**
 * What the current speed really buys over the rest of the drive, compared with holding the limit.
 * Positive [minutes] = sooner. [netMinutes] takes off the extra fuel stop when the faster pace needs one.
 */
data class Pace(
    val overKmh: Int,
    /** True when the driver is at the limit and the numbers describe "what if you did 10 over". */
    val whatIf: Boolean,
    val minutes: Double,
    val litres: Double,
    val cost: Double,
    val extraStops: Int,
    val netMinutes: Double,
) {
    companion object {
        /** Below this posted limit the stretch is in town, where speed is set by traffic. */
        private const val HIGHWAY = 80.0

        fun of(route: Route, fromKm: Double, kmh: Double, limitKmh: Double, fuelL: Double, s: Settings, toKm: Double = route.totalKm): Pace? {
            if (limitKmh.isNaN() || limitKmh < HIGHWAY) return null
            var over = Math.round(kmh - limitKmh).toDouble()
            val whatIf = over < 3
            if (whatIf) {
                if (over < -15) return null // slowed down for traffic or weather: nothing useful to say
                over = 10.0
            }
            over = over.coerceAtMost(60.0)
            var sec = 0.0
            var base = 0.0
            var fast = 0.0
            var i = route.index(fromKm)
            var a = fromKm
            while (i < route.pts.size - 1 && a < toKm) {
                val b = minOf(route.cumKm[i + 1], toKm)
                val d = b - a
                if (d > 0) {
                    val l = route.limit[i]
                    val posted = if (l.isNaN()) segmentSpeed(route, i) else l
                    if (posted >= HIGHWAY) {
                        sec += d / posted * 3600 - d / (posted + over) * 3600
                        base += d * s.per100At(posted) / 100
                        fast += d * s.per100At(posted + over) / 100
                    } else {
                        base += d * s.per100 / 100
                        fast += d * s.per100 / 100
                    }
                }
                a = b
                i++
            }
            val extra = fills(fast, fuelL, s) - fills(base, fuelL, s)
            val min = sec / 60
            return Pace(
                Math.round(over).toInt(), whatIf, min, fast - base, (fast - base) * s.price,
                extra, min - extra * s.fuelMin,
            )
        }

        /**
         * Seconds of driving to [toKm], staying [over] km/h above the limit (below it when negative) wherever
         * the limit is a highway's. In town, traffic sets the time, so the route's own time counts.
         */
        fun seconds(route: Route, fromKm: Double, toKm: Double, over: Double): Double {
            var sec = 0.0
            var i = route.index(fromKm)
            var a = fromKm
            while (i < route.pts.size - 1 && a < toKm) {
                val b = minOf(route.cumKm[i + 1], toKm)
                val usual = segmentSpeed(route, i)
                val posted = route.limit[i].let { if (it.isNaN()) usual else it }
                val v = if (posted >= HIGHWAY) (posted + over).coerceAtLeast(20.0) else usual
                if (b > a && v > 0) sec += (b - a) / v * 3600
                a = maxOf(a, b)
                i++
            }
            return sec
        }

        private fun segmentSpeed(r: Route, i: Int): Double {
            val t = r.cumSec[i + 1] - r.cumSec[i]
            return if (t <= 0) 0.0 else (r.cumKm[i + 1] - r.cumKm[i]) / t * 3600
        }

        private fun fills(need: Double, have: Double, s: Settings): Int {
            val short = need - max(0.0, have - s.reserveL)
            return if (short <= 0) 0 else ceil(short / (s.tankL - s.reserveL)).toInt()
        }

        fun minutesText(m: Double): String {
            val n = Math.round(abs(m)).toInt()
            return if (n < 1) "under 1 min" else if (n < 60) "$n min" else "${n / 60} h ${n % 60} min"
        }
    }
}

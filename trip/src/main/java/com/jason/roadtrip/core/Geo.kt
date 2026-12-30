package com.jason.roadtrip.core

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

data class LatLon(val lat: Double, val lon: Double)

object Geo {
    private const val R = 6371.0088

    fun km(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val dLat = Math.toRadians(bLat - aLat)
        val dLon = Math.toRadians(bLon - aLon)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * R * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun km(a: LatLon, b: LatLon) = km(a.lat, a.lon, b.lat, b.lon)

    fun bearing(a: LatLon, b: LatLon): Double {
        val la1 = Math.toRadians(a.lat)
        val la2 = Math.toRadians(b.lat)
        val d = Math.toRadians(b.lon - a.lon)
        val y = sin(d) * cos(la2)
        val x = cos(la1) * sin(la2) - sin(la1) * cos(la2) * cos(d)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    /** Distance in km from p to segment a-b, and how far along the segment (0..1) the closest point is. */
    fun toSegment(pLat: Double, pLon: Double, aLat: Double, aLon: Double, bLat: Double, bLon: Double): Pair<Double, Double> {
        val k = R * PI / 180
        val c = cos(Math.toRadians(pLat))
        val ax = (aLon - pLon) * k * c
        val ay = (aLat - pLat) * k
        val bx = (bLon - pLon) * k * c
        val by = (bLat - pLat) * k
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        return hypot(ax + t * dx, ay + t * dy) to t
    }

    fun decodePolyline(s: String, precision: Double = 1e6): List<LatLon> {
        val out = ArrayList<LatLon>()
        var i = 0
        var lat = 0L
        var lon = 0L
        fun next(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                val b = s[i++].code - 63
                result = result or ((b and 0x1f).toLong() shl shift)
                shift += 5
                if (b < 0x20) break
            }
            return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
        }
        while (i < s.length) {
            lat += next()
            lon += next()
            out += LatLon(lat / precision, lon / precision)
        }
        return out
    }

    fun encodePolyline(pts: List<LatLon>, precision: Double = 1e6): String {
        val sb = StringBuilder()
        fun put(v: Long) {
            var x = if (v < 0) (v shl 1).inv() else v shl 1
            while (x >= 0x20) {
                sb.append(((0x20 or (x and 0x1f).toInt()) + 63).toChar())
                x = x shr 5
            }
            sb.append((x.toInt() + 63).toChar())
        }
        var pLat = 0L
        var pLon = 0L
        for (p in pts) {
            val la = Math.round(p.lat * precision)
            val lo = Math.round(p.lon * precision)
            put(la - pLat)
            put(lo - pLon)
            pLat = la
            pLon = lo
        }
        return sb.toString()
    }

    /** Douglas-Peucker, tolerance in km. Iterative, because routes run to tens of thousands of points. */
    fun simplify(pts: List<LatLon>, tolKm: Double): List<LatLon> {
        if (pts.size < 3) return pts
        val keep = BooleanArray(pts.size)
        keep[0] = true
        keep[pts.size - 1] = true
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(0, pts.size - 1))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var worst = 0.0
            var at = -1
            for (i in a + 1 until b) {
                val d = toSegment(pts[i].lat, pts[i].lon, pts[a].lat, pts[a].lon, pts[b].lat, pts[b].lon).first
                if (d > worst) {
                    worst = d
                    at = i
                }
            }
            if (worst > tolKm && at > 0) {
                keep[at] = true
                stack.addLast(intArrayOf(a, at))
                stack.addLast(intArrayOf(at, b))
            }
        }
        return pts.filterIndexed { i, _ -> keep[i] }
    }
}

/**
 * A driving route. [cumKm] and [cumSec] are running totals at every shape point; [cumSec] is the
 * routing engine's own time, so it follows the road's normal speeds and knows nothing about traffic.
 */
class Route(val pts: List<LatLon>, val cumKm: DoubleArray, val cumSec: DoubleArray) {
    /** Posted limit in km/h for the piece starting at each point. NaN = not mapped. */
    val limit = DoubleArray(pts.size) { Double.NaN }

    /** Where the map was asked for the limit and answered, even if it had none to give. */
    val asked = BooleanArray(pts.size)

    /** The first stretch from [fromKm] on that still needs its limits, up to 120 km long. */
    fun unasked(fromKm: Double): IntRange? {
        fun open(i: Int) = limit[i].isNaN() && !asked[i]
        val a = (index(fromKm) until pts.size - 1).firstOrNull(::open) ?: return null
        var b = a + 1
        var last = b
        while (b < pts.size - 1 && cumKm[b + 1] - cumKm[a] < 120 && b - a < 8000) {
            if (open(b)) last = b + 1
            b++
        }
        return a..last
    }

    /** Turn-by-turn instructions in order; empty when the route came without them. */
    var turns: List<Turn> = emptyList()

    val totalKm get() = cumKm.last()
    val totalSec get() = cumSec.last()

    private fun indexAt(cum: DoubleArray, v: Double): Int {
        if (v <= 0) return 0
        val i = cum.binarySearch(v)
        return (if (i >= 0) i else -i - 2).coerceIn(0, cum.size - 2)
    }

    fun index(km: Double) = indexAt(cumKm, km)

    private fun lerp(x: DoubleArray, y: DoubleArray, v: Double): Double {
        val i = indexAt(x, v)
        val d = x[i + 1] - x[i]
        val t = if (d <= 0) 0.0 else ((v - x[i]) / d).coerceIn(0.0, 1.0)
        return y[i] + t * (y[i + 1] - y[i])
    }

    fun secAt(km: Double) = lerp(cumKm, cumSec, km)
    fun kmAt(sec: Double) = lerp(cumSec, cumKm, sec)

    fun pointAt(km: Double): LatLon {
        val i = index(km)
        val d = cumKm[i + 1] - cumKm[i]
        val t = if (d <= 0) 0.0 else ((km - cumKm[i]) / d).coerceIn(0.0, 1.0)
        val a = pts[i]
        val b = pts[i + 1]
        return LatLon(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
    }

    fun limitAt(km: Double) = limit[index(km)]

    class Snap(val km: Double, val offKm: Double)

    /** Closest place on the route, looking only between [fromKm] and [toKm]. */
    fun snap(p: LatLon, fromKm: Double = 0.0, toKm: Double = totalKm): Snap {
        var best = Double.MAX_VALUE
        var at = fromKm
        val last = index(toKm.coerceIn(0.0, totalKm))
        for (i in index(fromKm.coerceAtLeast(0.0))..last) {
            val a = pts[i]
            val b = pts[i + 1]
            val (d, t) = Geo.toSegment(p.lat, p.lon, a.lat, a.lon, b.lat, b.lon)
            if (d < best) {
                best = d
                at = cumKm[i] + t * (cumKm[i + 1] - cumKm[i])
            }
        }
        return Snap(at, best)
    }

    /**
     * Where the route first comes past [p] after [fromKm]. Unlike [snap] this isn't fooled by a
     * route that comes back along the same road.
     */
    fun firstPass(p: LatLon, fromKm: Double): Double {
        var best = Double.MAX_VALUE
        var at = fromKm
        for (i in index(fromKm) until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            val (d, t) = Geo.toSegment(p.lat, p.lon, a.lat, a.lon, b.lat, b.lon)
            val km = cumKm[i] + t * (cumKm[i + 1] - cumKm[i])
            if (km < fromKm) continue
            if (d < best) {
                best = d
                at = km
            } else if (best < 0.5 && km > at + 3) break
        }
        return at
    }

    companion object {
        /** [legSec] lists (first point, last point, seconds); time is spread by distance inside each. */
        fun build(pts: List<LatLon>, legSec: List<Triple<Int, Int, Double>>): Route {
            require(pts.size >= 2) { "empty route" }
            val km = DoubleArray(pts.size)
            for (i in 1 until pts.size) km[i] = km[i - 1] + Geo.km(pts[i - 1], pts[i])
            val sec = DoubleArray(pts.size)
            for ((a, b, s) in legSec) {
                if (b <= a) continue
                val len = km[b] - km[a]
                for (i in a + 1..b) {
                    val share = if (len > 0) (km[i] - km[i - 1]) / len else 1.0 / (b - a)
                    sec[i] = s * share
                }
            }
            for (i in 1 until sec.size) sec[i] += sec[i - 1]
            return Route(pts, km, sec)
        }
    }
}

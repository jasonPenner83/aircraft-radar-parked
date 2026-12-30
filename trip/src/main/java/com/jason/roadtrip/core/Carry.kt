package com.jason.roadtrip.core

/**
 * Moves what's known about one route onto another that mostly follows the same roads. A detour or an
 * added stop then takes one request instead of looking up every station, limit and forecast again.
 */
object Carry {
    /** Copies speed limits over and returns the share of [to] that runs along [from]. */
    fun limits(from: Route, to: Route): Double {
        var near = 0.0
        var same = 0.0
        var lookAgain = 0.0
        var matched = false
        for (i in 0 until to.pts.size - 1) {
            val len = to.cumKm[i + 1] - to.cumKm[i]
            // Half-way along the piece, so a crossing road's point doesn't count as a match.
            val a = to.pts[i]
            val b = to.pts[i + 1]
            val mid = LatLon((a.lat + b.lat) / 2, (a.lon + b.lon) / 2)
            var s: Route.Snap? = null
            if (matched) s = from.snap(mid, near - .5, near + 5 + len)
            if ((s == null || s.offKm > .03) && to.cumKm[i] >= lookAgain) {
                s = from.snap(mid)
                lookAgain = to.cumKm[i] + 1
            }
            matched = s != null && s.offKm <= .03
            if (!matched) continue
            near = s!!.km
            same += len
            to.limit[i] = from.limitAt(near)
        }
        return if (to.totalKm > 0) same / to.totalKm else 0.0
    }

    fun pois(l: List<Poi>, to: Route) = l.mapNotNull { p ->
        val s = to.snap(LatLon(p.lat, p.lon))
        if (s.offKm > 2.6) null else p.copy(km = s.km, offKm = s.offKm)
    }.sortedBy { it.km }

    fun towns(l: List<Town>, from: Route, to: Route) = l.mapNotNull { t ->
        val s = to.snap(from.pointAt(t.km))
        if (s.offKm > 3) null else t.copy(km = s.km)
    }

    fun wx(l: List<WxPoint>, from: Route, to: Route): List<WxPoint> {
        val out = l.dropLast(1).mapNotNull { w ->
            val s = to.snap(from.pointAt(w.km))
            if (s.offKm > 25) null else w.moved(s.km)
        }.sortedBy { it.km }
        return if (l.isEmpty()) l else out + l.last().moved(to.totalKm)
    }

    private fun WxPoint.moved(km: Double) = WxPoint(km, name, utcOffsetSec, times, hours, zone)
}

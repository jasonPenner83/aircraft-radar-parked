package com.jason.roadtrip

import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Move
import com.jason.roadtrip.core.Poi
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Town
import com.jason.roadtrip.core.Turn
import com.jason.roadtrip.core.Wx
import com.jason.roadtrip.core.WxPoint
import com.jason.roadtrip.net.Place

/** A made-up drive roughly along the Trans-Canada from Winnipeg to Regina, with made-up weather. */
object Fake {
    private val line = listOf(
        LatLon(49.895, -97.138), LatLon(49.89, -97.35), LatLon(49.97, -98.29), LatLon(49.93, -98.94), LatLon(49.82, -99.65),
        LatLon(49.87, -99.95), LatLon(49.84, -100.93), LatLon(49.93, -101.6), LatLon(50.14, -101.67),
        LatLon(50.41, -102.6), LatLon(50.52, -103.67), LatLon(50.45, -104.6),
    )

    fun route(): Route {
        val pts = ArrayList<LatLon>()
        for (i in 0 until line.size - 1) for (k in 0 until 50) {
            val t = k / 50.0
            pts += LatLon(line[i].lat + t * (line[i + 1].lat - line[i].lat), line[i].lon + t * (line[i + 1].lon - line[i].lon))
        }
        pts += line.last()
        val r = Route.build(pts, emptyList())
        val sec = DoubleArray(pts.size) { r.cumKm[it] / 100 * 3600 }
        return Route(pts, r.cumKm, sec).also { it.limit.fill(100.0); it.limit.fill(110.0, 60, 400); it.limit.fill(50.0, 0, 20)
            it.turns = turns(it) }
    }

    private fun turns(r: Route) = listOf(
        Turn(2.0, Move.RIGHT, "Turn right onto Portage Avenue, MB 1", "Portage Avenue", "Turn right onto Portage Avenue"),
        Turn(62.0, Move.RAMP_RIGHT, "Take the exit on the right onto Trans-Canada Highway toward Brandon", "Trans-Canada Highway", "Take the exit on the right toward Brandon"),
        Turn(62.3, Move.MERGE, "Merge onto Trans-Canada Highway", "Trans-Canada Highway", "Merge onto Trans-Canada Highway"),
        Turn(400.0, Move.LEFT, "Turn left onto Grant Road", "Grant Road", "Turn left onto Grant Road"),
        Turn(r.totalKm, Move.ARRIVE, "Arrive at your destination", "", "You have arrived"),
    )

    fun poi(r: Route, km: Double, name: String, fuel: Boolean = true, off: Double = .3, h24: Boolean = false) =
        r.pointAt(km).let { Poi(km, off, it.lat, it.lon, name, fuel, h24) }

    fun wx(code: Int, t: Double, gust: Double = 20.0, snow: Double = 0.0, vis: Double = 20000.0, day: Boolean = true) =
        Wx(code, t, t - 6, snow, 0.0, .1, vis, gust * .6, gust, day)

    fun trip(now: Long): Trip {
        val r = route()
        val hour = now / 3600 * 3600
        val n = 14
        val pts = (0..n).map { i ->
            val km = r.totalKm * i / n
            val w = when {
                i < 5 -> wx(1, -9.0 - i)
                i < 8 -> wx(3, -13.0, 35.0)
                i < 10 -> wx(73, -12.0, 52.0, .8, 4000.0)
                i < 12 -> wx(75, -11.0, 72.0, 2.4, 700.0)
                else -> wx(2, -16.0, 30.0, day = false)
            }
            WxPoint(km, listOf("Winnipeg", "Elie", "Portage", "Sidney", "Carberry", "Brandon", "Griswold", "Virden", "Moosomin", "Whitewood",
                "Broadview", "Grenfell", "Indian Head", "Balgonie", "Regina")[i], if (i > 7) -6 * 3600 else -6 * 3600,
                LongArray(72) { hour + it * 3600L }, List(72) { w })
        }
        return Trip(Place("Regina", "Saskatchewan, Canada", 50.45, -104.6), now, r,
            listOf(poi(r, 80.0, "Shell"), poi(r, 205.0, "Petro-Canada", h24 = true), poi(r, 290.0, "Esso"), poi(r, 410.0, "Co-op", h24 = true), poi(r, 530.0, "Petro-Canada")),
            listOf(Town(80.0, 1.0, "Portage la Prairie", 1), Town(207.0, 2.0, "Brandon", 0), Town(290.0, 1.0, "Virden", 1), Town(412.0, 1.0, "Broadview", 1)),
            pts, now)
    }
}

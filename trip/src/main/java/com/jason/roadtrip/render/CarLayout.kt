package com.jason.roadtrip.render

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.core.LatLon

/** Arranges the car screen: arrival on top, pace on the left, timeline along the bottom, map in the rest. */
class CarLayout(private val ren: TripRenderer) {
    /** Follow the truck closely, or show everything still ahead. */
    var follow = false
    /** Set once the driver pans or zooms; cleared by the overview button. */
    var free = false

    fun draw(c: Canvas, w: Int, h: Int, safe: Rect, e: TripEngine) {
        // Sync 3 cuts off a strip on the right, so keep words away from that edge.
        val d = (h / 415f).coerceIn(.8f, 3f)
        ren.dp = d
        val g = 8 * d
        val area = RectF(safe.left + g, safe.top + g, minOf(safe.right.toFloat(), w - 18 * d) - g, safe.bottom - g)
        val t = e.trip
        if (t == null) {
            ren.cam.zoom = 6.0
            e.here?.let {
                ren.cam.x = Camera.wx(it.lon)
                ren.cam.y = Camera.wy(it.lat)
            }
            ren.map(c, w, h, area)
            c.drawColor(0x990E1620.toInt())
            if (e.busy != null) ren.message(c, area, e.busy!!, "")
            else if (e.error != null) ren.message(c, area, "Couldn't plan that trip", e.error!!)
            else ren.message(c, area, "No trip planned", "Search here, or plan it in Road Trip on your phone")
            return
        }
        val timeline = RectF(area.left, area.bottom - 86 * d, area.right, area.bottom)
        val pace = RectF(area.left, area.top, area.left + 176 * d, timeline.top - g)
        val arrival = RectF(pace.right + g, area.top, area.right, area.top + 40 * d)
        val map = RectF(pace.right + g, arrival.bottom + g, area.right, timeline.top - g)

        if (!free) {
            val inner = RectF(map).apply { inset(26 * d, 22 * d) }
            if (follow && e.here != null) {
                val ahead = (0..8).map { t.route.pointAt((e.kmNow + it * 5).coerceAtMost(t.route.totalKm)) }
                ren.cam.fit(ahead + e.here!!, inner, w, h, ren.tileSize(), 13.0)
            } else {
                val from = t.route.index(e.kmNow)
                val pts = t.route.pts
                val step = ((pts.size - from) / 400).coerceAtLeast(1)
                val some = ArrayList<LatLon>()
                for (i in from until pts.size step step) some += pts[i]
                some += pts.last()
                e.here?.let { some += it }
                ren.cam.fit(some, inner, w, h, ren.tileSize())
            }
        }
        ren.map(c, w, h, map)
        ren.route(c, w, h, e)
        ren.arrival(c, arrival, e)
        ren.pace(c, pace, e)
        ren.timeline(c, timeline, e)
        val note = e.busy ?: if (e.wxNow) "Weather right now" else null
        if (note != null) ren.pill(c, map.left, map.top, note)
    }
}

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
    /** Show the whole route even though a turn is close. */
    var wide = false
    /** Set once the driver pans or zooms; cleared by the overview button. */
    var free = false
        set(v) {
            field = v
            freeAt = System.currentTimeMillis()
        }
    private var freeAt = 0L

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
        val guiding = e.guiding
        val close = e.closeUp()
        if (!close) wide = false
        // While giving directions, a moved map finds its own way back.
        if (free && guiding && System.currentTimeMillis() - freeAt > 20_000) free = false

        // Near a turn the timeline makes room for the map and a bigger turn.
        val turnH = if (!guiding) 0f else if (close) 74 * d else 56 * d
        val bottom = if (close) area.bottom + g else area.bottom - 86 * d
        val timeline = RectF(area.left, area.bottom - 86 * d, area.right, area.bottom)
        val pace = RectF(area.left, area.top, area.left + 176 * d, bottom - g)
        val left = pace.right + g
        val turn = RectF(left, area.top, area.right, area.top + turnH)
        val top = if (guiding) turn.bottom + g else area.top
        val arrival = if (close) RectF(left, area.bottom - 34 * d, area.right, area.bottom)
            else RectF(left, top, area.right, top + (if (guiding) 34 else 40) * d)
        val map = if (close) RectF(left, top, area.right, arrival.top - g) else RectF(left, arrival.bottom + g, area.right, timeline.top - g)

        if (!free) {
            val inner = RectF(map).apply { inset(26 * d, 22 * d) }
            if (close && !wide) ren.cam.fit(TripRenderer.closeUp(e), inner, w, h, ren.tileSize(), 16.0)
            else if (follow && e.here != null) {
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
        if (!close) ren.timeline(c, timeline, e)
        if (guiding) ren.turn(c, turn, e)
        val note = e.busy ?: if (e.wxNow) "Weather right now" else null
        if (note != null) ren.pill(c, map.left, map.top, note)
    }
}

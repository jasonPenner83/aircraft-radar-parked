package com.jason.roadtrip.render

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import com.jason.roadtrip.Trip
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.core.LatLon

/**
 * Arranges the car screen. Normally that's a full map the way Google Maps has it: the turn at the top left,
 * the arrival and the speed at the bottom. [side] puts a list beside the turn,
 * and [details] swaps in the weather timeline and the pace panel.
 */
class CarLayout(private val ren: TripRenderer) {
    /** Weather along the way and what the speed is worth, instead of the plain map. */
    var details = false
    /** The whole route on the plain map, instead of the truck. */
    var overview = false
    enum class Side { STOPS, WEATHER, INFO }

    /** A list beside the turn: arrival times or weather at the stops, or where the truck is. */
    var side: Side? = null
    /** The map is still swinging round to the heading, so another frame is wanted. */
    var turning = false; private set
    /** Android Auto's buttons are showing over the top of the map. */
    var buttonsUp = false
    /** Light colours, for daytime. */
    var light = false
    var theme = Theme.STANDARD
    /** Where the arrival bar was last drawn, for taps on it. */
    var bar: RectF? = null; private set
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
        // The phone draws with the same colours on the same thread, and stays dark.
        Ink.light = light
        Ink.theme = theme
        try {
            paint(c, w, h, safe, e)
        } finally {
            Ink.light = false
            Ink.theme = Theme.STANDARD
        }
    }

    private fun paint(c: Canvas, w: Int, h: Int, safe: Rect, e: TripEngine) {
        // Sync 3 cuts off a strip on the right, so keep words away from that edge.
        val d = (h / 415f).coerceIn(.8f, 3f)
        ren.dp = d
        turning = false
        if (details || e.trip == null) ren.cam.turn = 0f
        bar = null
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
            c.drawColor((Ink.BG and 0xFFFFFF) or 0x99000000.toInt())
            if (side == Side.INFO) ren.info(c, area, e)
            else if (e.busy != null) ren.message(c, area, e.busy!!, "")
            else if (e.error != null) ren.message(c, area, "Couldn't plan that trip", e.error!!)
            else ren.message(c, area, "No trip planned", "Search here, or plan it in Road Trip on your phone")
            return
        }
        if (!details) return maps(c, w, h, area, g, d, e, t)
        val guiding = e.guiding
        val close = e.closeUp()
        if (!close) wide = false
        // While giving directions, a moved map finds its own way back.
        if (free && guiding && System.currentTimeMillis() - freeAt > 20_000) free = false

        // Near a turn the timeline makes room for the map and a bigger turn.
        val slim = area.width() - 184 * d < 460 * d
        val turnH = if (!guiding) 0f else if (slim) 112 * d else if (close) 74 * d else 56 * d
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
                ren.cam.fit(rest(e, t), inner, w, h, ren.tileSize())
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

    private fun maps(c: Canvas, w: Int, h: Int, area: RectF, g: Float, d: Float, e: TripEngine, t: Trip) {
        val guiding = e.guiding
        if (free && e.driving && System.currentTimeMillis() - freeAt > 20_000) free = false
        // As far from the top as from the side. Android Auto's buttons are at the other end of that row.
        // Next to the media card the buttons reach that far, so the turn moves down while they show.
        val narrow = area.width() < 620 * d
        val top = if (narrow && buttonsUp) area.top else minOf(area.top, area.left)
        val turn = RectF(area.left, top, minOf(area.left + 326 * d, area.right), top + 100 * d)
        // The speed keeps its place, and the arrival takes what's left.
        val room = (area.width() - if (e.driving) 136 * d + g else 0f) / d
        val two = (e.barTimes() != null || e.findingPace()) && room >= 330
        val card = RectF(area.left, area.bottom - 74 * d, area.left + (if (two) minOf(398f, room) else minOf(236f, room)) * d, area.bottom)
        // Where nothing covers the map.
        val under = if (guiding) turn.bottom + 38 * d else area.top
        val list = if (narrow) RectF(maxOf(area.left, area.right - 420 * d), under, area.right, area.bottom)
            else RectF(maxOf(turn.right + g, area.right - 420 * d), area.top, area.right, card.top - g)
        // In a narrow view a list takes the lower part to itself.
        val alone = narrow && side != null
        val warned = com.jason.roadtrip.Ahead.entering(e)
        val open = if (alone) RectF(if (guiding) turn.right else area.left, top, area.right, list.top)
            else if (narrow && guiding && (overview || !e.driving || !e.trackUp)) RectF(area.left, under, area.right, card.top)
            else if (side != null) RectF(area.left, if (guiding) turn.bottom + 32 * d else area.top, list.left, card.top - (if (warned != null) 58 * d else 0f))
            else RectF(if (guiding) turn.right else area.left, area.top, area.right, card.top)
        val here = e.here
        if (!free) {
            if (e.driving && !overview && here != null) chase(e, here, open, w, h)
            else {
                ren.cam.turn = 0f
                ren.cam.fit(rest(e, t), RectF(open).apply { inset(minOf(30 * d, width() / 5), minOf(26 * d, height() / 5)) }, w, h, ren.tileSize())
            }
        }
        // The two clocks go beside the speed if there's room. Otherwise over the arrival on the left, where the truck never is.
        val clocks = if (alone) null else e.clocks()
        val beside = area.right - card.right - (if (e.driving) 136 * d + 2 * g else g) >= TripRenderer.CLOCKS * d
        val credit = if (alone) list.top else if (narrow || (clocks != null && beside)) card.top else area.bottom
        // An open list reaches down to the clocks, so the credit and the compass go beside it.
        val creditX = if (side != null && !narrow && clocks != null && beside) list.left - g else area.right
        ren.map(c, w, h, RectF(open.left, open.top, creditX, credit))
        ren.thick = if (e.driving && !overview) 1.6f else 1.1f
        ren.route(c, w, h, e)
        ren.thick = 1f
        if (!alone) ren.eta(c, card, e)
        bar = if (alone) null else card
        if (e.driving && !alone) ren.speed(c, card.right + g, area.bottom, e)
        if (clocks != null) {
            if (beside) ren.clocks(c, area.right, card.bottom, clocks)
            else ren.clocks(c, area.left + TripRenderer.CLOCKS * d, card.top - g - (if (warned != null) 58 * d else 0f), clocks)
        }
        if (guiding) ren.turnCard(c, turn, e)
        if (side == Side.STOPS) ren.stopList(c, list, e)
        if (side == Side.WEATHER) ren.weatherList(c, list, e)
        if (side == Side.INFO) ren.info(c, list, e)
        if (!alone) warned?.let { ren.warning(c, area.left, card.top - g, 326 * d, it, e) }
        if (ren.cam.turn != 0f) ren.compass(c, creditX - 20 * d, credit - 36 * d)
        val note = e.busy ?: if (e.wxNow) "Weather right now" else null
        if (note != null) ren.pill(c, open.left + g, if (side != null) open.top + g else area.top, note)
    }

    /** Keeps the truck in view with most of the room ahead of it, closer in as a turn comes up or in town. */
    private fun chase(e: TripEngine, here: LatLon, open: RectF, w: Int, h: Int) {
        val next = if (e.guiding) e.nextTurn()?.let { it.km - e.kmNow } else null
        val v = if (e.speed.isNaN()) 0.0 else e.speed
        ren.cam.zoom = if (next != null && next < .5) 16.0 else if (v < 70 || (next != null && next < 2)) 15.0 else 13.0
        val k = ren.cam.size(ren.tileSize())
        swing(if (e.trackUp && !e.heading.isNaN()) -e.heading.toFloat() else 0f)
        // Which way the truck points on the screen.
        val a = Math.toRadians((if (e.heading.isNaN()) 0.0 else e.heading) + ren.cam.turn)
        val ahead = if (e.heading.isNaN()) 0f else .3f
        val dx = w / 2f - (open.centerX() - Math.sin(a) * open.width() * ahead)
        val dy = h / 2f - (open.centerY() + Math.cos(a) * open.height() * ahead)
        val b = Math.toRadians(-ren.cam.turn.toDouble())
        ren.cam.x = Camera.wx(here.lon) + (dx * Math.cos(b) - dy * Math.sin(b)) / k
        ren.cam.y = Camera.wy(here.lat) + (dx * Math.sin(b) + dy * Math.cos(b)) / k
    }

    /** Turns the map the short way round, a part of the way each frame. */
    private fun swing(to: Float) {
        val off = ((to - ren.cam.turn) % 360 + 540) % 360 - 180
        val near = kotlin.math.abs(off) < 2 || !swung
        swung = true
        turning = !near
        ren.cam.turn = (if (near) to else ren.cam.turn + off * .35f) % 360
    }

    private var swung = false

    /** Everything still to drive, thinned out. */
    private fun rest(e: TripEngine, t: Trip): List<LatLon> {
        val from = t.route.index(e.kmNow)
        val pts = t.route.pts
        val step = ((pts.size - from) / 400).coerceAtLeast(1)
        return (from until pts.size step step).map { pts[it] } + pts.last() + listOfNotNull(e.here)
    }
}

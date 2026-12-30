package com.jason.roadtrip.render

import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import com.jason.roadtrip.Trip
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.core.LatLon

/**
 * Arranges the car screen. Normally that's a full map the way Google Maps has it: the turn at the top left,
 * the arrival and the speed at the bottom. [side] opens a list over the map,
 * and nothing under it moves.
 */
class CarLayout(private val ren: TripRenderer) {
    /** The whole route on the plain map, instead of the truck. */
    var overview = false
    enum class Side { STOPS, WEATHER, INFO, REST, FUEL, FIND, TRIPS, START }

    /** The open list. */
    var side: Side? = null
        set(v) {
            field = v
            page = 0
            asked = false
        }
    /** Which part of a long list shows. */
    var page = 0
    private var pages = 1

    /** Turns to the next or the previous part of the list. */
    fun turn(by: Int, around: Boolean) {
        page = if (around) Math.floorMod(page + by, pages) else (page + by).coerceIn(0, pages - 1)
    }
    /** The app asked whether it's time for a rest, rather than the driver. */
    var asked = false
    /** What a tap on each part of the open list means. */
    private var taps: List<Pair<RectF, Any>> = emptyList()
    /** Where the fuel warning was last drawn. */
    var pill: RectF? = null; private set

    fun tapped(x: Float, y: Float): Any? = taps.firstOrNull { it.first.contains(x, y) }?.second
    /** Whether a spot is on the open list, so a tap that misses doesn't reach what's under it. */
    fun covered(x: Float, y: Float) = listed && list.contains(x, y)
    /** A list is showing. Without a trip that's the one to pick a trip from, even with nothing opened. */
    var listed = false; private set
    private var list = RectF()
    /** The map is still swinging round to the heading, so another frame is wanted. */
    var turning = false; private set
    /** Android Auto's buttons are showing over the top of the map. */
    var buttonsUp = false
    /** Light colours, for daytime. */
    var light = false
    var theme = Theme.STANDARD
    /** Where the arrival bar was last drawn, for taps on it. */
    var bar: RectF? = null; private set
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
        if (e.trip == null) ren.cam.turn = 0f
        bar = null
        pill = null
        taps = emptyList()
        listed = false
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
            if (side == Side.INFO) show(c, area, Panel.info(e))
            else if (e.busy != null) ren.message(c, area, e.busy!!, "")
            else show(c, area, Panel.trips(e))
            return
        }
        maps(c, w, h, area, g, d, e, t)
    }

    private fun content(e: TripEngine) = when (side) {
        null -> null
        Side.STOPS -> Panel.stops(e, ren::iconFor)
        Side.WEATHER -> Panel.weather(e)
        Side.INFO -> Panel.info(e)
        Side.REST -> Panel.rest(e, asked)
        Side.FUEL -> Panel.fuel(e)
        Side.FIND -> Panel.find(e, ren::kindIcon)
        Side.TRIPS -> Panel.trips(e)
        Side.START -> Panel.summary(e)
    }

    private fun show(c: Canvas, box: RectF, q: Panel) {
        list = box
        listed = true
        pages = ren.pages(q, box)
        page = page.coerceIn(0, pages - 1)
        taps = ren.panel(c, box, q, page)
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
        val two = e.driving && room >= 330
        val card = RectF(area.left, area.bottom - 74 * d, area.left + (if (two) minOf(398f, room) else minOf(236f, room)) * d, area.bottom)
        // Where nothing covers the map. An open list is left out of it on purpose, so the truck stays where it was.
        val under = if (guiding) turn.bottom + 38 * d else area.top
        val warned = com.jason.roadtrip.Ahead.entering(e)
        val open = if (narrow && guiding && (overview || !e.driving || !e.trackUp)) RectF(area.left, under, area.right, card.top)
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
        val clocks = e.clocks()
        val beside = area.right - card.right - (if (e.driving) 136 * d + 2 * g else g) >= TripRenderer.CLOCKS * d
        val box = if (narrow) RectF(maxOf(area.left, area.right - 420 * d), if (guiding) turn.bottom + g else top, area.right, card.top - g)
            else RectF(maxOf(turn.right + g, area.right - 420 * d), area.top, area.right, card.top - g)
        val q = content(e)
        // Beside the media card a short list keeps to the bottom, clear of the turn and the truck.
        if (q != null && narrow) box.top = maxOf(box.top, box.bottom - ren.high(q, box))
        // The map's source has to stay readable, so it goes over a list that's in its place.
        val credit = if (q != null && narrow) box.top else if (narrow || (clocks != null && beside)) card.top else area.bottom
        ren.map(c, w, h, RectF(open.left, open.top, area.right, credit))
        ren.thick = if (e.driving && !overview) 1.6f else 1.1f
        ren.route(c, w, h, e)
        ren.thick = 1f
        ren.eta(c, card, e)
        bar = card
        if (e.driving) ren.speed(c, card.right + g, area.bottom, e)
        // What stands on the arrival card, from the bottom up. An open list that reaches over it hides it.
        var foot = card.top - g
        val clear = side == null || !narrow
        if (warned != null && clear) {
            ren.warning(c, area.left, foot, 326 * d, warned, e)
            foot -= 58 * d
        }
        val low = com.jason.roadtrip.Fuel.warning(e)
        if (low != null && clear) {
            pill = ren.fuelPill(c, area.left, foot, 326 * d, low)
            foot -= TripRenderer.PILL * d + g
        }
        if (clocks != null) {
            if (beside) ren.clocks(c, area.right, card.bottom, clocks)
            else if (clear && foot - 74 * d >= under) ren.clocks(c, area.left + TripRenderer.CLOCKS * d, foot, clocks)
        }
        if (guiding) ren.turnCard(c, turn, e)
        if (ren.cam.turn != 0f && (q == null || !narrow)) ren.compass(c, area.right - 20 * d, credit - 36 * d)
        val note = e.busy ?: if (e.wxNow) "Weather right now" else null
        if (note != null) ren.pill(c, open.left + g, area.top, note)
        if (q != null) show(c, box, q)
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

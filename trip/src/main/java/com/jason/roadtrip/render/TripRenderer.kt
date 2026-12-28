package com.jason.roadtrip.render

import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.LinearGradient
import android.graphics.Shader
import com.jason.roadtrip.Trip
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.core.Itinerary
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Pace
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Stop
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.core.Turn
import com.jason.roadtrip.core.Turns
import com.jason.roadtrip.core.Way
import com.jason.roadtrip.core.Wx
import com.jason.roadtrip.core.WxPoint
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

/** Names the other ways to go, on the map and in the list. */
fun letter(i: Int) = ('A' + i).toString()

/** Web-Mercator camera. World coordinates run 0..1 on both axes. */
class Camera {
    var x = 0.27
    var y = 0.34
    var zoom = 4.0
    /** How far the map is turned clockwise around the middle of the view, in degrees. Only the car screen turns it. */
    var turn = 0f

    fun size(tile: Float) = 2.0.pow(zoom) * tile

    companion object {
        fun wx(lon: Double) = (lon + 180) / 360
        fun wy(lat: Double): Double {
            val r = Math.toRadians(lat)
            return (1 - ln(tan(r) + 1 / kotlin.math.cos(r)) / PI) / 2
        }

        fun lat(y: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * y))))
    }

    /** Fits points into [box] of a view that is [w] x [h]. */
    fun fit(pts: List<LatLon>, box: RectF, w: Int, h: Int, tile: Float, maxZoom: Double = 12.0) {
        if (pts.isEmpty() || box.width() <= 0 || box.height() <= 0) return
        val x0 = pts.minOf { wx(it.lon) }
        val x1 = pts.maxOf { wx(it.lon) }
        val y0 = pts.minOf { wy(it.lat) }
        val y1 = pts.maxOf { wy(it.lat) }
        val s = min(box.width() / max(x1 - x0, 1e-7), box.height() / max(y1 - y0, 1e-7))
        zoom = (ln(s / tile) / ln(2.0)).coerceIn(3.0, maxZoom)
        val k = size(tile)
        x = (x0 + x1) / 2 + (w / 2f - box.centerX()) / k
        y = (y0 + y1) / 2 + (h / 2f - box.centerY()) / k
    }
}

/**
 * Draws the trip: dark map, route coloured by the weather, stops, and (on the car screen) the pace
 * meter and the timeline. [dp] scales everything; the phone and the car use the same drawing.
 */
class TripRenderer(private val tiles: TileStore) {
    val cam = Camera()
    var dp = 1f
    /** Shows the points that shape the route, for working on it. */
    var edit = false
    /** Other ways to go, drawn under the route with a letter each. */
    var ways: List<Way> = emptyList()
    /** Makes the route bolder, for a map that's close in. */
    var thick = 1f
    private val tile get() = 256f * max(1f, dp * .9f)

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bold = Theme.entries.map { Typeface.create(it.colours?.strong ?: "sans-serif-medium", Typeface.BOLD) }
    private val plain = Theme.entries.map { Typeface.create(it.colours?.plain ?: "sans-serif", Typeface.NORMAL) }
    private val r = RectF()
    private val path = Path()

    /** Turns OpenStreetMap's light tiles into a quiet dark map, so the route is what stands out. */
    private val dark = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        val m = ColorMatrix().apply { setSaturation(.25f) }
        m.postConcat(ColorMatrix(floatArrayOf(
            -.62f, 0f, 0f, 0f, 172f,
            0f, -.62f, 0f, 0f, 180f,
            0f, 0f, -.62f, 0f, 190f,
            0f, 0f, 0f, 1f, 0f,
        )))
        colorFilter = ColorMatrixColorFilter(m)
    }

    /** By day the tiles only lose a little colour, so the route still stands out. */
    private val day = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(.6f) }) }

    /** Runs the map from a theme's dark colour, for open land, to its bright one, for words and roads. */
    private val tinted = Theme.entries.map { t ->
        val k = t.colours ?: return@map dark
        fun row(shift: Int): FloatArray {
            val lo = (k.mapLo shr shift and 0xFF).toFloat()
            val hi = (k.mapHi shr shift and 0xFF).toFloat()
            // Land on these tiles is about 95% bright.
            val f = (hi - lo) / .95f / 255f
            return floatArrayOf(-.3f * f, -.59f * f, -.11f * f, 0f, lo + f * .95f * 255)
        }
        Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(row(16) + row(8) + row(0) + floatArrayOf(0f, 0f, 0f, 1f, 0f))) }
    }

    fun tileSize() = tile

    // ---- map ----

    fun map(c: Canvas, w: Int, h: Int, creditBox: RectF) {
        c.drawColor(Ink.BG)
        val z = floor(cam.zoom + .15).toInt().coerceIn(2, 17)
        val n = 1 shl z
        val size = cam.size(tile)
        val ts = size / n
        val left = cam.x * size - w / 2.0
        val top = cam.y * size - h / 2.0
        val src = Rect()
        val look = if (Ink.theme != Theme.STANDARD) tinted[Ink.theme.ordinal] else if (Ink.light) day else dark
        // Turned, the view reaches further out, but only the tiles that touch it are wanted.
        val a = Math.toRadians(cam.turn.toDouble())
        val co = kotlin.math.cos(a)
        val si = kotlin.math.sin(a)
        val outX = (kotlin.math.abs(w * co) + kotlin.math.abs(h * si) - w) / 2
        val outY = (kotlin.math.abs(w * si) + kotlin.math.abs(h * co) - h) / 2
        val reach = ts / 2 * (kotlin.math.abs(co) + kotlin.math.abs(si))
        c.save()
        c.rotate(cam.turn, w / 2f, h / 2f)
        for (ty in floor((top - outY) / ts).toInt()..floor((top + h + outY) / ts).toInt()) {
            if (ty !in 0 until n) continue
            for (tx in floor((left - outX) / ts).toInt()..floor((left + w + outX) / ts).toInt()) {
                val mx = (tx + .5) * ts - left - w / 2.0
                val my = (ty + .5) * ts - top - h / 2.0
                if (kotlin.math.abs(mx * co - my * si) > w / 2.0 + reach || kotlin.math.abs(mx * si + my * co) > h / 2.0 + reach) continue
                val wrapped = Math.floorMod(tx, n)
                r.set((tx * ts - left).toFloat(), (ty * ts - top).toFloat(), ((tx + 1) * ts - left).toFloat(), ((ty + 1) * ts - top).toFloat())
                val b = tiles.get(z, wrapped, ty)
                if (b != null) {
                    c.drawBitmap(b, null, r, look)
                    continue
                }
                for (up in 1..4) {
                    if (z - up < 0) break
                    val q = tiles.peek(z - up, wrapped shr up, ty shr up) ?: continue
                    val f = q.width shr up
                    if (f < 1) break
                    val sx = (wrapped and ((1 shl up) - 1)) * f
                    val sy = (ty and ((1 shl up) - 1)) * f
                    src.set(sx, sy, sx + f, sy + f)
                    c.drawBitmap(q, src, r, look)
                    break
                }
            }
        }
        c.restore()
        text(10f, Ink.DIM, false)
        p.textAlign = Paint.Align.RIGHT
        c.drawText("© OpenStreetMap", creditBox.right - 6 * dp, creditBox.bottom - 6 * dp, p)
        p.textAlign = Paint.Align.LEFT
    }

    private fun sx(lon: Double, size: Double, w: Int) = ((Camera.wx(lon) - cam.x) * size + w / 2.0).toFloat()
    private fun sy(lat: Double, size: Double, h: Int) = ((Camera.wy(lat) - cam.y) * size + h / 2.0).toFloat()

    fun route(c: Canvas, w: Int, h: Int, e: TripEngine) {
        c.save()
        c.rotate(cam.turn, w / 2f, h / 2f)
        onMap(c, w, h, e)
        c.restore()
    }

    /** Draws a sign on a turned map the right way up. */
    private inline fun upright(c: Canvas, x: Float, y: Float, draw: () -> Unit) {
        c.save()
        c.rotate(-cam.turn, x, y)
        draw()
        c.restore()
    }

    private fun onMap(c: Canvas, w: Int, h: Int, e: TripEngine) {
        val t = e.trip
        val size = cam.size(tile)
        if (t != null) {
            val from = e.kmNow
            for (x in ways) {
                line(c, x.route, 0.0, x.route.totalKm, w, h, size, Ink.EDGE, 8f)
                line(c, x.route, 0.0, x.route.totalKm, w, h, size, 0xFF9AA8B5.toInt(), 4.5f)
            }
            line(c, t, 0.0, from, w, h, size, 0xFF5A6875.toInt(), 3f)
            line(c, t, from, t.route.totalKm, w, h, size, Ink.EDGE, 8.5f)
            // Weather is the line; what the road itself is reported to be like is its edge.
            for (x in rough(e)) line(c, t, max(from, x.from), x.to, w, h, size, Ink.risk(x.risk), 11f)
            for (x in rough(e)) line(c, t, max(from, x.from), x.to, w, h, size, Ink.EDGE, 7.5f)
            for ((a, b, risk) in bands(e)) line(c, t, a, b, w, h, size, Ink.risk(risk), 5f)
            t.start?.let { if (from < 1) disc(c, sx(it.lon, size, w), sy(it.lat, size, h), 7f, Ink.GREEN, 0xFFFFFFFF.toInt()) }
            for (v in t.vias) {
                if (!v.stop || v.kind != StopKind.PASS || v.km < from) continue
                val x = sx(v.lon, size, w)
                val y = sy(v.lat, size, h)
                disc(c, x, y, 11f, Ink.PANEL, Ink.TEXT)
                upright(c, x, y) { Icons.pin(c, x, y, 15 * dp, Ink.TEXT, Ink.PANEL) }
            }
            e.plan?.stops?.filter { it.km > from }?.forEach { s ->
                val x = sx(s.lon, size, w)
                val y = sy(s.lat, size, h)
                disc(c, x, y, 11f, Ink.PANEL, Ink.TEXT)
                upright(c, x, y) { stopIcon(c, s, x, y, 13 * dp) }
            }
            if (edit) for (v in t.vias) if (!v.stop && v.km >= from) disc(c, sx(v.lon, size, w), sy(v.lat, size, h), 6f, 0xFFFFFFFF.toInt(), Ink.ROUTE)
            // Above the line, so a stop at the same spot doesn't hide it.
            for (x in shut(e)) {
                val q = t.route.pointAt(max(from, x.from))
                val x0 = sx(q.lon, size, w)
                val y0 = sy(q.lat, size, h)
                upright(c, x0, y0) { Icons.warn(c, x0, y0 - 16 * dp, 26 * dp, Ink.RED, Ink.BG) }
            }
            if (e.guiding) e.nextTurn()?.let { n ->
                val q = t.route.pointAt(n.km)
                disc(c, sx(q.lon, size, w), sy(q.lat, size, h), 5f, 0xFFFFFFFF.toInt(), Ink.EDGE)
            }
            val x = sx(t.dest.lon, size, w)
            val y = sy(t.dest.lat, size, h)
            disc(c, x, y, 12f, Ink.TEXT, Ink.BG)
            upright(c, x, y) { Icons.flag(c, x, y, 14 * dp, Ink.BG) }
        }
        ways.forEachIndexed { i, x ->
            val q = x.through.firstOrNull() ?: x.route.pointAt(x.route.totalKm / 2)
            val a = sx(q.lon, size, w)
            val b = sy(q.lat, size, h)
            disc(c, a, b, 11f, Ink.TEXT, Ink.BG)
            text(14f, Ink.BG, true)
            p.textAlign = Paint.Align.CENTER
            upright(c, a, b) { c.drawText(letter(i), a, b + 5 * dp, p) }
            p.textAlign = Paint.Align.LEFT
        }
        val me = e.here ?: return
        val x = sx(me.lon, size, w)
        val y = sy(me.lat, size, h)
        disc(c, x, y, 9f, Ink.ROUTE, 0xFFFFFFFF.toInt())
        if (!e.heading.isNaN()) {
            c.save()
            c.rotate(e.heading.toFloat(), x, y)
            path.reset()
            path.moveTo(x, y - 20 * dp)
            path.lineTo(x - 7 * dp, y - 11 * dp)
            path.lineTo(x + 7 * dp, y - 11 * dp)
            path.close()
            p.style = Paint.Style.FILL
            p.color = Ink.ARROW
            c.drawPath(path, p)
            c.restore()
        }
    }

    private fun stopIcon(c: Canvas, s: Stop, x: Float, y: Float, size: Float) {
        val own = s.own
        if (own != null) Icons.own(c, own, x, y, size, Ink.TEXT, Ink.PANEL)
        else if (s.fuel) Icons.pump(c, x, y, size, Ink.TEXT, Ink.PANEL) else Icons.cup(c, x, y, size, Ink.TEXT)
    }

    private fun disc(c: Canvas, x: Float, y: Float, rad: Float, fill: Int, ring: Int) {
        p.style = Paint.Style.FILL
        p.color = ring
        c.drawCircle(x, y, (rad + 2) * dp, p)
        p.color = fill
        c.drawCircle(x, y, rad * dp, p)
    }

    /** A point being dragged across a view [w] x [h], tied to where the route is now. */
    fun pulled(c: Canvas, w: Int, h: Int, x: Float, y: Float, ends: List<LatLon>) {
        val size = cam.size(tile)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = 3 * dp
        p.color = 0xFFFFFFFF.toInt()
        for (q in ends) c.drawLine(sx(q.lon, size, w), sy(q.lat, size, h), x, y, p)
        disc(c, x, y, 9f, 0xFFFFFFFF.toInt(), Ink.ROUTE)
    }

    /** What's under a spot on the view. */
    fun at(x: Float, y: Float, w: Int, h: Int): LatLon {
        val size = cam.size(tile)
        return LatLon(Camera.lat(cam.y + (y - h / 2.0) / size), (cam.x + (x - w / 2.0) / size) * 360 - 180)
    }

    /** How far a place is from a spot on the view, in dp. */
    fun away(q: LatLon, x: Float, y: Float, w: Int, h: Int): Float {
        val size = cam.size(tile)
        return kotlin.math.hypot(sx(q.lon, size, w) - x, sy(q.lat, size, h) - y) / dp
    }

    private fun line(c: Canvas, t: Trip, a: Double, b: Double, w: Int, h: Int, size: Double, color: Int, width: Float) =
        line(c, t.route, a, b, w, h, size, color, width)

    private fun line(c: Canvas, rt: Route, a: Double, b: Double, w: Int, h: Int, size: Double, color: Int, width: Float) {
        if (b - a < 0.05) return
        path.reset()
        val s = rt.pointAt(a)
        var lx = sx(s.lon, size, w)
        var ly = sy(s.lat, size, h)
        path.moveTo(lx, ly)
        for (i in rt.index(a) + 1..rt.index(b)) {
            val x = sx(rt.pts[i].lon, size, w)
            val y = sy(rt.pts[i].lat, size, h)
            if (kotlin.math.abs(x - lx) + kotlin.math.abs(y - ly) < 1.5f) continue
            path.lineTo(x, y)
            lx = x
            ly = y
        }
        val e = rt.pointAt(b)
        path.lineTo(sx(e.lon, size, w), sy(e.lat, size, h))
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = width * dp * thick
        p.color = color
        c.drawPath(path, p)
    }

    // ---- timeline ----

    /** Weather along the bottom, with stops on the line: here on the left, the destination on the right. */
    fun timeline(c: Canvas, box: RectF, e: TripEngine) {
        val t = e.trip ?: return
        val pl = e.plan ?: return
        panel(c, box)
        val end = t.route.totalKm
        val from = e.kmNow
        val span = max(end - from, .1)
        val x0 = box.left + 30 * dp
        val x1 = box.right - 42 * dp
        val y = box.bottom - 18 * dp
        fun x(km: Double) = (x0 + (km - from) / span * (x1 - x0)).toFloat()

        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.BUTT
        p.strokeWidth = 6 * dp
        for (q in rough(e)) {
            p.color = Ink.risk(q.risk)
            p.strokeWidth = 13 * dp
            c.drawLine(x(max(from, q.from)), y, x(q.to), y, p)
            p.color = Ink.EDGE
            p.strokeWidth = 9 * dp
            c.drawLine(x(max(from, q.from)), y, x(q.to), y, p)
        }
        p.strokeWidth = 6 * dp
        for ((a, b, risk) in bands(e)) {
            p.color = Ink.risk(risk)
            c.drawLine(x(a), y, x(b), y, p)
        }
        for (v in t.vias) {
            if (!v.stop || v.kind != StopKind.PASS || v.km <= from) continue
            disc(c, x(v.km), y, 9f, Ink.PANEL, Ink.TEXT)
            Icons.pin(c, x(v.km), y, 13 * dp, Ink.TEXT, Ink.PANEL)
        }
        for (s in pl.stops) {
            if (s.km <= from) continue
            disc(c, x(s.km), y, 9f, Ink.PANEL, Ink.TEXT)
            stopIcon(c, s, x(s.km), y, 11 * dp)
        }
        for (q in shut(e)) Icons.warn(c, x(max(from, q.from)), y - 14 * dp, 16 * dp, Ink.RED, Ink.BG)
        disc(c, x0, y, 5f, Ink.ROUTE, 0xFFFFFFFF.toInt())
        disc(c, x1, y, 9f, Ink.TEXT, Ink.BG)
        Icons.flag(c, x1, y, 11 * dp, Ink.BG)

        // One weather reading per slot, evenly spread, always including here and the destination.
        val slots = floor((x1 - x0) / (84 * dp)).toInt().coerceIn(1, 7)
        for (i in 0..slots) {
            val km = from + span * i / slots
            val w = t.wxNear(km) ?: continue
            val at = pl.etaAt(km)
            val v = w.at(if (e.wxNow) e.now() else at)
            val cx = x(km)
            text(12.5f, Ink.DIM, false)
            p.textAlign = Paint.Align.CENTER
            c.drawText(e.timeAt(at, km).substringAfterLast("day ").let { short(it) }, cx, box.top + 17 * dp, p)
            if (v == null) {
                c.drawText("–", cx, box.top + 42 * dp, p)
                continue
            }
            Icons.sky(c, v.sky, v.day, cx - 13 * dp, box.top + 34 * dp, 24 * dp)
            text(16f, if (v.risk == Risk.OK) Ink.TEXT else Ink.risk(v.risk), true)
            p.textAlign = Paint.Align.LEFT
            c.drawText(v.temp, cx + 2 * dp, box.top + 40 * dp, p)
        }
        p.textAlign = Paint.Align.LEFT
    }

    /** "Wed 3:40 PM" reads better as "3:40 PM" in a narrow slot. */
    private fun short(s: String) = if (s.substringBefore(' ').contains(':')) s else s.substringAfter(' ')

    // ---- pace ----

    /** Speed against the limit, and what it's worth over the rest of the drive. */
    fun pace(c: Canvas, box: RectF, e: TripEngine) {
        val t = e.trip ?: return
        val pl = e.plan ?: return
        panel(c, box)
        val limit = t.route.limitAt(e.kmNow)
        val v = if (e.speed.isNaN()) 0.0 else e.speed
        val cx = box.centerX()
        val pc = e.pace
        val rad = min(box.width() * .36f, box.height() * .3f)
        val cy = box.top + rad + 14 * dp

        // Dial: 40 km/h either side of the limit, blue up to it, amber then red past it.
        val lo = if (limit.isNaN()) 0.0 else max(0.0, limit - 40)
        val hi = if (limit.isNaN()) 140.0 else limit + 40
        fun ang(k: Double) = (150 + 240 * ((k - lo) / (hi - lo)).coerceIn(0.0, 1.0)).toFloat()
        r.set(cx - rad, cy - rad, cx + rad, cy + rad)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.BUTT
        p.strokeWidth = 8 * dp
        p.color = Ink.LINE
        c.drawArc(r, 150f, 240f, false, p)
        if (v > 3) {
            p.color = Ink.ROUTE
            val top = if (limit.isNaN()) v else min(v, limit)
            c.drawArc(r, 150f, ang(top) - 150f, false, p)
            if (!limit.isNaN() && v > limit) {
                p.color = if (v > limit + 15) Ink.RED else Ink.AMBER
                c.drawArc(r, ang(limit), ang(v) - ang(limit), false, p)
            }
        }
        if (!limit.isNaN()) {
            val a = Math.toRadians(ang(limit).toDouble())
            p.color = Ink.TEXT
            p.strokeWidth = 3 * dp
            val ca = Math.cos(a).toFloat()
            val sa = Math.sin(a).toFloat()
            c.drawLine(cx + ca * (rad - 7 * dp), cy + sa * (rad - 7 * dp), cx + ca * (rad + 7 * dp), cy + sa * (rad + 7 * dp), p)
        }
        p.textAlign = Paint.Align.CENTER
        text(rad / dp * .72f, Ink.TEXT, true)
        c.drawText(if (e.speed.isNaN()) "–" else "${Math.round(v)}", cx, cy + rad * .2f, p)
        text(12.5f, Ink.DIM, false)
        c.drawText(if (limit.isNaN()) "km/h" else "limit ${limit.toInt()}", cx, cy + rad * .55f, p)

        var y = cy + rad + 14 * dp
        val lines = paceLines(pc, e, pl)
        for ((i, l) in lines.withIndex()) {
            if (y > box.bottom - 4 * dp) break
            text(if (i == 0) 18f else 14f, l.second, i == 0)
            fitText(l.first, box.width() - 16 * dp)
            c.drawText(l.first, cx, y, p)
            y += (if (i == 0) 19 else 17) * dp
        }
        p.textAlign = Paint.Align.LEFT
    }

    companion object {

        private fun rough(e: TripEngine) = e.trip?.report?.roads?.filter { it.risk != Risk.OK && it.to > e.kmNow }?.sortedBy { it.risk } ?: emptyList()
        /** How wide the two clocks are. */
        const val CLOCKS = 152

        private fun shut(e: TripEngine) = rough(e).filter { it.closed }

        /** What to show when a turn is close: from here to a little past it. */
        fun closeUp(e: TripEngine): List<LatLon> {
            val t = e.trip ?: return emptyList()
            val n = e.nextTurn()?.km ?: return emptyList()
            // A turn that's still a while off is shown from half-way, close enough to see the roads.
            val to = min(n, e.kmNow + 2.5)
            val pts = (0..10).map { t.route.pointAt(e.kmNow + (to - e.kmNow) * it / 10) } +
                listOf(.05, .1, .15).map { t.route.pointAt((to + it).coerceAtMost(t.route.totalKm)) }
            return e.here?.let { pts + it } ?: pts
        }

        /** The words under the dial. Kept apart from the drawing so they can be tested. */
        fun paceLines(pc: Pace?, e: TripEngine, pl: Itinerary): List<Pair<String, Int>> {
            val l = gainLines(pc, e, pl)
            val a = e.arrivals() ?: return l
            // Right under the headline, so they're the last to go when the panel is short.
            return l.take(1) + ("Arrive ${e.timeAt(a.mine, a.km)}" to Ink.TEXT) + l.drop(1)
        }

        /** What the pace is worth, such as "4 min sooner" and "than at the limit". */
        fun limitText(a: TripEngine.Arrivals, e: TripEngine): Pair<String, String> {
            val min = Math.round((a.limit - a.mine) / 60.0)
            return if (min == 0L) "Same time" to "as at the limit"
            else e.hm(Math.abs(min) * 60.0) + (if (min > 0) " sooner" else " later") to "than at the limit"
        }

        private fun gainLines(pc: Pace?, e: TripEngine, pl: Itinerary): List<Pair<String, Int>> {
            val left = "${(pl.route.totalKm - e.kmNow).toInt()} km to go"
            if (pc == null) return listOf(left to Ink.TEXT, "Fuel ${e.fuelPct()?.toInt() ?: 100}%" to Ink.DIM)
            val gain = Pace.minutesText(pc.minutes)
            val cost = TripEngine.money(pc.cost)
            val stop = if (pc.extraStops > 0) " + a fuel stop" else ""
            return if (pc.whatIf) listOf(
                "Good pace" to Ink.GREEN,
                "10 over saves $gain" to Ink.DIM,
                "and costs $cost$stop" to Ink.DIM,
            ) else if (pc.extraStops > 0 && pc.netMinutes <= 1) listOf(
                "${pc.overKmh} over gains nothing" to Ink.AMBER,
                "The extra fuel stop" to Ink.TEXT,
                "eats the $gain" to Ink.TEXT,
            ) else listOf(
                "${pc.overKmh} over" to Ink.AMBER,
                "Arrive $gain sooner" to Ink.TEXT,
                "for $cost$stop" to Ink.TEXT,
            )
        }

        /** Route pieces with the weather risk that applies to each, half-way between forecast points. */
        fun bands(e: TripEngine): List<Triple<Double, Double, Risk?>> {
            val t = e.trip ?: return emptyList()
            val pl = e.plan ?: return emptyList()
            val end = t.route.totalKm
            val pts = t.wx.filter { it.km >= e.kmNow - 40 }
            if (pts.isEmpty()) return listOf(Triple(e.kmNow, end, null))
            val out = ArrayList<Triple<Double, Double, Risk?>>()
            for ((i, w) in pts.withIndex()) {
                val a = if (i == 0) e.kmNow else max(e.kmNow, (pts[i - 1].km + w.km) / 2)
                val b = if (i == pts.size - 1) end else (w.km + pts[i + 1].km) / 2
                if (b <= a) continue
                val risk = wxFor(e, w, pl)?.risk
                val last = out.lastOrNull()
                if (last != null && last.third == risk) out[out.size - 1] = Triple(last.first, b, risk)
                else out += Triple(a, b, risk)
            }
            return out
        }

        fun wxFor(e: TripEngine, w: WxPoint, pl: Itinerary): Wx? = w.at(if (e.wxNow) e.now() else pl.etaAt(w.km))
    }

    // ---- next turn ----

    /** The next turn: how far, how long, at what time, and what to do. */
    fun turn(c: Canvas, box: RectF, e: TripEngine) {
        val t = e.trip ?: return
        val ahead = e.turnsAhead()
        val n = ahead.firstOrNull() ?: return
        val km = n.km - e.kmNow
        val sec = e.untilTurn(n.km)
        val bar = if (sec < 40) Ink.BAR_SOON else Ink.BAR
        fill(c, box, bar, if (Ink.theme == Theme.STANDARD) bar else Ink.CARD_END)
        if (box.width() < 460 * dp) return tallTurn(c, box, e, t, n, ahead.getOrNull(1), km, sec)
        val tall = box.height() >= 64 * dp
        val s = box.height() * .68f
        Icons.turn(c, n.move, box.left + box.height() * .5f, box.centerY(), s, Ink.ON_CARD, Ink.BAR)

        val x = box.left + box.height()
        val at = "${e.away(sec)} · ${e.timeAt(e.now() + sec.toLong(), n.km)}"
        text(15f, Ink.ON_BAR, false)
        val atW = p.measureText(at)
        text(if (tall) 27f else 22f, Ink.ON_CARD, true)
        val dist = Turns.distance(km)
        val col = max(atW, p.measureText(dist))
        c.drawText(dist, x, box.top + box.height() * .47f, p)
        text(15f, Ink.ON_BAR, false)
        c.drawText(at, x, box.top + box.height() * .83f, p)

        val next = ahead.getOrNull(1)?.takeIf { it.km - n.km < .5 }
        val tx = x + col + 16 * dp
        val room = box.right - 10 * dp - tx
        text(18f, Ink.ON_CARD, true)
        val lines = wrap(n.text, room, if (next != null && !tall) 1 else 2)
        val step = 21 * dp
        val rows = lines.size + if (next != null) 1 else 0
        var y = box.centerY() - (rows - 1) * step / 2 + 6 * dp
        for (l in lines) {
            c.drawText(l, tx, y, p)
            y += step
        }
        if (next != null) {
            text(14f, Ink.ON_BAR, false)
            c.drawText(wrap("Then ${next.text.replaceFirstChar { it.lowercase() }}", room, 1)[0], tx, y, p)
        }
    }

    /** The same on a narrow screen: distance and time on top, the instruction across the full width. */
    private fun tallTurn(c: Canvas, box: RectF, e: TripEngine, t: Trip, n: Turn, after: Turn?, km: Double, sec: Double) {
        val top = box.top + 30 * dp
        Icons.turn(c, n.move, box.left + 30 * dp, top, 42 * dp, Ink.ON_CARD, Ink.BAR)
        text(28f, Ink.ON_CARD, true)
        c.drawText(Turns.distance(km), box.left + 60 * dp, top + 10 * dp, p)
        text(17f, Ink.ON_BAR, false)
        p.textAlign = Paint.Align.RIGHT
        c.drawText("${e.away(sec)} · ${e.timeAt(e.now() + sec.toLong(), n.km)}", box.right - 12 * dp, top + 8 * dp, p)
        p.textAlign = Paint.Align.LEFT
        val next = after?.takeIf { it.km - n.km < .5 }
        val room = box.width() - 24 * dp
        text(18f, Ink.ON_CARD, true)
        var y = box.top + 76 * dp
        for (l in wrap(n.text, room, if (next != null) 1 else 2)) {
            c.drawText(l, box.left + 12 * dp, y, p)
            y += 23 * dp
        }
        if (next != null) {
            text(15f, Ink.ON_BAR, false)
            c.drawText(wrap("Then ${next.text.replaceFirstChar { it.lowercase() }}", room, 1)[0], box.left + 12 * dp, y, p)
        }
    }

    /** Breaks [s] into at most [max] lines of [room], ending in "…" when it doesn't fit. */
    private fun wrap(s: String, room: Float, max: Int): List<String> {
        val out = ArrayList<String>()
        var left = s
        while (left.isNotEmpty() && out.size < max) {
            var n = p.breakText(left, true, room, null)
            if (n >= left.length) {
                out += left
                break
            }
            if (out.size == max - 1) {
                out += left.take((n - 1).coerceAtLeast(0)).trimEnd() + "…"
                break
            }
            n = left.lastIndexOf(' ', n).takeIf { it > 0 } ?: n.coerceAtLeast(1)
            out += left.take(n)
            left = left.drop(n).trimStart()
        }
        return out.ifEmpty { listOf("") }
    }

    // ---- arrival ----

    /** Top line on the car screen: when you get there and what it's like. */
    fun arrival(c: Canvas, box: RectF, e: TripEngine) {
        val t = e.trip ?: return
        val pl = e.plan ?: return
        panel(c, box)
        // On a trip with a night in it, tonight's stop is the arrival that matters.
        val bed = pl.stops.firstOrNull { it.night && it.km > e.kmNow }
        val km = bed?.km ?: t.route.totalKm
        val w = if (bed != null) t.wxNear(km) else t.wx.lastOrNull()
        val at = e.etaOf(km, bed?.eta ?: pl.arrival)
        val wx = w?.at(at)
        text(17f, Ink.TEXT, true)
        val spare = if (bed == null) com.jason.roadtrip.Ahead.spareText(pl)?.let { "  ($it)" } ?: "" else ""
        val a = "${bed?.name ?: t.dest.name}  ${e.timeAt(at, km)}$spare"
        val room = box.width() - (if (wx != null) 220 else 20) * dp
        fitText(a, room)
        c.drawText(a, box.left + 10 * dp, box.centerY() + 6 * dp, p)
        if (wx != null) {
            text(15f, if (wx.risk == Risk.OK) Ink.TEXT else Ink.risk(wx.risk), true)
            val s = "${wx.temp} ${wx.label}"
            fitText(s, 160 * dp)
            p.textAlign = Paint.Align.RIGHT
            c.drawText(s, box.right - 10 * dp, box.centerY() + 5 * dp, p)
            val tw = p.measureText(s)
            p.textAlign = Paint.Align.LEFT
            Icons.sky(c, wx.sky, wx.day, box.right - tw - 26 * dp, box.centerY(), 22 * dp)
        }
    }

    // ---- the plain map ----

    /** The next turn on a green card: how far, which way, which road, and what follows right after. */
    fun turnCard(c: Canvas, box: RectF, e: TripEngine) {
        val t = e.trip ?: return
        val l = e.turnsAhead()
        val n = l.firstOrNull() ?: return
        val km = n.km - e.kmNow
        val sec = e.untilTurn(n.km)
        l.getOrNull(1)?.takeIf { it.km - n.km < .5 }?.let {
            val b = RectF(box.left, box.bottom - 14 * dp, box.right, box.bottom + 32 * dp)
            fill(c, b, Ink.THEN)
            Icons.turn(c, it.move, b.left + 24 * dp, b.bottom - 16 * dp, 22 * dp, Ink.ON_THEN, Ink.THEN)
            text(15f, Ink.ON_THEN, false)
            c.drawText(wrap("Then ${it.text.replaceFirstChar { x -> x.lowercase() }}", b.width() - 54 * dp, 1)[0], b.left + 44 * dp, b.bottom - 11 * dp, p)
        }
        fill(c, box, Ink.CARD, Ink.CARD_END)
        Icons.turn(c, n.move, box.left + 36 * dp, box.top + 36 * dp, 50 * dp, Ink.ON_CARD, Ink.CARD)
        val x = box.left + 72 * dp
        text(29f, Ink.ON_CARD, true)
        val dist = Turns.distance(km)
        c.drawText(dist, x, box.top + 32 * dp, p)
        val used = p.measureText(dist)
        text(14f, Ink.ON_CARD_DIM, false)
        fitText("${e.away(sec)} · ${e.timeAt(e.now() + sec.toLong(), n.km)}", box.right - 10 * dp - x - used - 12 * dp)
        p.textAlign = Paint.Align.RIGHT
        c.drawText("${e.away(sec)} · ${e.timeAt(e.now() + sec.toLong(), n.km)}", box.right - 10 * dp, box.top + 30 * dp, p)
        p.textAlign = Paint.Align.LEFT
        text(18f, Ink.ON_CARD, true)
        var y = box.top + 58 * dp
        for (s in wrap(n.text, box.right - 10 * dp - x, 2)) {
            c.drawText(s, x, y, p)
            y += 22 * dp
        }
    }

    /** Time left, distance and arrival, planned stops included; tonight's bed counts as arriving. */
    fun eta(c: Canvas, box: RectF, e: TripEngine) {
        val t = e.trip ?: return
        val pl = e.plan ?: return
        fill(c, box, Ink.PANEL)
        val next = if (e.barNext) pl.stops.firstOrNull { it.km > e.kmNow } else null
        val bed = next ?: pl.stops.firstOrNull { it.night && it.km > e.kmNow }
        val km = bed?.km ?: t.route.totalKm
        val at = e.etaOf(km, bed?.eta ?: pl.arrival)
        val x = box.left + 14 * dp
        val a = if (box.width() >= 330 * dp) e.barTimes() else null
        val x2 = box.right - 152 * dp
        val finding = a == null && box.width() >= 330 * dp && e.findingPace()
        val room = (if (a != null || finding) x2 - 20 * dp else box.right - 8 * dp) - x
        text(25f, if (pl.spare.let { it != null && it < 0 }) Ink.RED else Ink.GREEN, true)
        val left = e.hm((at - if (e.driving) e.now() else pl.startEpoch).coerceAtLeast(0).toDouble())
        c.drawText(left, x, box.top + 29 * dp, p)
        text(17f, Ink.TEXT, false)
        fitText("${(km - e.kmNow).toInt()} km · ${e.timeAt(at, km)}", room)
        c.drawText("${(km - e.kmNow).toInt()} km · ${e.timeAt(at, km)}", x, box.top + 50 * dp, p)
        text(12.5f, Ink.DIM, false)
        c.drawText(wrap("${if (next != null) "next: " else "to "}${bed?.name ?: t.dest.name}", room, 1)[0], x, box.top + 66 * dp, p)
        if (a == null && !finding) return
        p.color = Ink.LINE
        c.drawRect(x2 - 14 * dp, box.top + 12 * dp, x2 - 13 * dp, box.bottom - 12 * dp, p)
        if (a == null) {
            text(13f, Ink.DIM, false)
            c.drawText("Working out", x2, box.top + 33 * dp, p)
            c.drawText("your pace", x2, box.top + 51 * dp, p)
            return
        }
        val (much, than) = limitText(a, e)
        text(17f, if (a.mine < a.limit - 30) Ink.AMBER else Ink.TEXT, true)
        fitText(much, box.right - 10 * dp - x2)
        c.drawText(much, x2, box.top + 33 * dp, p)
        text(13f, Ink.DIM, false)
        c.drawText(than, x2, box.top + 55 * dp, p)
    }

    /** Every stop still ahead and the destination, with the arrival at this speed and at the limit side by side. */
    fun stopList(c: Canvas, box: RectF, e: TripEngine) {
        val t = e.trip ?: return
        val all = e.stopTimes()
        if (all.isEmpty()) return
        val head = 28 * dp
        val row = 43 * dp
        // The destination always stays on the list.
        val fits = ((box.height() - head) / row).toInt().coerceAtLeast(2)
        val l = if (all.size <= fits) all else all.take(fits - 1) + all.last()
        fill(c, RectF(box.left, box.top, box.right, box.top + head + row * l.size), Ink.PANEL)
        val two = l.any { it.mine != null }
        val x2 = box.right - 12 * dp
        val x1 = x2 - 84 * dp
        text(13f, Ink.DIM, false)
        c.drawText(if (l.size < all.size) "${all.size - l.size} more not shown" else "Stops ahead", box.left + 12 * dp, box.top + 20 * dp, p)
        p.textAlign = Paint.Align.RIGHT
        if (two) c.drawText("Your pace", x1, box.top + 20 * dp, p)
        c.drawText(if (two) "At limit" else "Arrival", x2, box.top + 20 * dp, p)
        p.textAlign = Paint.Align.LEFT
        for ((i, s) in l.withIndex()) {
            val y = box.top + head + row * i
            p.color = Ink.LINE
            c.drawRect(box.left + 12 * dp, y, x2, y + dp, p)
            val stop = s.stop
            if (stop != null) stopIcon(c, stop, box.left + 24 * dp, y + row / 2, 22 * dp)
            else {
                p.color = Ink.TEXT
                c.drawCircle(box.left + 24 * dp, y + row / 2, 11 * dp, p)
                Icons.flag(c, box.left + 24 * dp, y + row / 2, 11 * dp, Ink.BG)
            }
            val x = box.left + 44 * dp
            val room = (if (two) x1 else x2) - 74 * dp - x
            text(15f, Ink.TEXT, true)
            c.drawText(wrap(stop?.let { it.name.ifEmpty { it.town.ifEmpty { it.kind } } } ?: t.dest.name, room, 1)[0], x, y + 19 * dp, p)
            text(12.5f, Ink.DIM, false)
            val stay = if (stop == null) "" else if (stop.night) " · overnight" else " · ${stop.minutes} min stop"
            c.drawText(wrap("${Math.round(s.km - e.kmNow)} km$stay", room, 1)[0], x, y + 36 * dp, p)
            p.textAlign = Paint.Align.RIGHT
            for ((right, at) in listOf(x1 to s.mine, x2 to s.limit)) {
                if (at == null) continue
                val said = e.timeAt(at, s.km)
                // The day and the time zone go under the time, when they need saying.
                val parts = short(said).split(" ", limit = 3)
                val under = listOfNotNull(said.substringBefore(' ').takeIf { said != short(said) }, parts.getOrNull(2)).joinToString(" ")
                text(15f, Ink.TEXT, true)
                c.drawText(parts.take(2).joinToString(" "), right, y + (if (under.isEmpty()) 27 else 19) * dp, p)
                if (under.isEmpty()) continue
                text(12.5f, Ink.DIM, false)
                c.drawText(under, right, y + 36 * dp, p)
            }
            p.textAlign = Paint.Align.LEFT
        }
    }

    /** The weather at each stop and on arrival, with the warnings in between. */
    fun weatherList(c: Canvas, box: RectF, e: TripEngine) {
        val all = com.jason.roadtrip.Ahead.weatherList(e)
        if (all.isEmpty()) return
        val head = 28 * dp
        val row = 43 * dp
        val fits = ((box.height() - head) / row).toInt().coerceAtLeast(2)
        // The destination and the worst warning always stay on the list.
        val worst = all.filter { it.warning != null }.maxByOrNull { it.wx!!.risk }
        val keep = setOfNotNull(all.last(), worst)
        val l = if (all.size <= fits) all else (keep + (all - keep).take((fits - keep.size).coerceAtLeast(0))).sortedBy { it.km }
        fill(c, RectF(box.left, box.top, box.right, box.top + head + row * l.size), Ink.PANEL)
        val x2 = box.right - 12 * dp
        text(13f, Ink.DIM, false)
        c.drawText(if (l.size < all.size) "Weather when you get there · ${all.size - l.size} more not shown" else "Weather when you get there", box.left + 12 * dp, box.top + 20 * dp, p)
        for ((i, s) in l.withIndex()) {
            val y = box.top + head + row * i
            p.color = Ink.LINE
            c.drawRect(box.left + 12 * dp, y, x2, y + dp, p)
            val x = s.wx
            val bad = x != null && x.risk != Risk.OK
            if (s.warning != null) Icons.warn(c, box.left + 24 * dp, y + row / 2, 24 * dp, Ink.risk(x!!.risk), Ink.BG)
            else if (x != null) Icons.sky(c, x.sky, x.day, box.left + 24 * dp, y + row / 2, 26 * dp)
            // What it's like, on the right. A warning says that in its name, so there it's the wind.
            val said = if (x == null) "No forecast yet" else if (s.warning != null) "gusts ${x.gustKmh.toInt()} km/h" else x.label
            p.textAlign = Paint.Align.RIGHT
            text(15f, Ink.TEXT, true)
            if (x != null) c.drawText(x.temp, x2, y + 19 * dp, p)
            text(12.5f, if (bad && s.warning == null) Ink.risk(x!!.risk) else Ink.DIM, false)
            c.drawText(said, x2, y + 36 * dp, p)
            val used = p.measureText(said)
            p.textAlign = Paint.Align.LEFT
            val left = box.left + 44 * dp
            text(15f, if (s.warning != null) Ink.risk(x!!.risk) else Ink.TEXT, true)
            c.drawText(wrap(s.name, x2 - 52 * dp - left, 1)[0], left, y + 19 * dp, p)
            text(12.5f, Ink.DIM, false)
            val away = Math.round(s.km - e.kmNow)
            val where = s.warning?.let { w ->
                (if (away < 1) "Here" else "In $away km") + ", for ${Math.round(w.to - s.km).coerceAtLeast(1)} km"
            } ?: "$away km · ${s.time}"
            c.drawText(wrap(where, x2 - used - 10 * dp - left, 1)[0], left, y + 36 * dp, p)
        }
    }

    /** The numbers on the info page. The rows share the height there is. */
    fun info(c: Canvas, box: RectF, e: TripEngine) {
        val l = com.jason.roadtrip.Whereabouts.lines(e)
        val row = min(38 * dp, box.height() / l.size)
        fill(c, RectF(box.left, box.top, box.right, box.top + row * l.size), Ink.PANEL)
        val x1 = box.left + 14 * dp
        val x2 = box.right - 12 * dp
        for ((i, s) in l.withIndex()) {
            val y = box.top + row * i
            val base = y + row / 2 + 6 * dp
            p.color = Ink.LINE
            if (i > 0) c.drawRect(x1, y, x2, y + dp, p)
            text(14f, Ink.DIM, false)
            c.drawText(s.name, x1, base, p)
            val left = x1 + p.measureText(s.name) + 12 * dp
            p.textAlign = Paint.Align.RIGHT
            text(17f, Ink.TEXT, true)
            fitText(s.value, x2 - left)
            c.drawText(s.value, x2, base, p)
            p.textAlign = Paint.Align.LEFT
        }
    }

    /** A warning that's close, standing on [bottom]. */
    fun warning(c: Canvas, left: Float, bottom: Float, width: Float, w: com.jason.roadtrip.Ahead.Warning, e: TripEngine) {
        val b = RectF(left, bottom - 50 * dp, left + width, bottom)
        val color = Ink.risk(w.wx.risk)
        fill(c, b, Ink.PANEL)
        Icons.warn(c, b.left + 27 * dp, b.centerY(), 30 * dp, color, Ink.BG)
        val x = b.left + 52 * dp
        val room = b.right - 10 * dp - x
        val away = Math.round(w.from - e.kmNow)
        text(17f, color, true)
        c.drawText(wrap(if (away < 1) "${w.wx.label} here" else "${w.wx.label} in $away km", room, 1)[0], x, b.top + 21 * dp, p)
        text(13.5f, Ink.TEXT, false)
        val more = Math.round(w.to - maxOf(w.from, e.kmNow)).coerceAtLeast(1)
        c.drawText(wrap("For $more km · ${w.wx.temp}, gusts ${w.wx.gustKmh.toInt()} km/h", room, 1)[0], x, b.top + 40 * dp, p)
    }

    /** Points north on a turned map. */
    fun compass(c: Canvas, x: Float, y: Float) {
        disc(c, x, y, 13f, Ink.PANEL, Ink.LINE)
        c.save()
        c.rotate(cam.turn, x, y)
        p.style = Paint.Style.FILL
        for ((tip, color) in listOf(-10f to Ink.RED, 10f to Ink.DIM)) {
            path.reset()
            path.moveTo(x, y + tip * dp)
            path.lineTo(x - 4 * dp, y)
            path.lineTo(x + 4 * dp, y)
            path.close()
            p.color = color
            c.drawPath(path, p)
        }
        c.restore()
    }

    /** The speed, and the limit on a sign beside it. Standing on [bottom], starting at [x]. */
    fun speed(c: Canvas, x: Float, bottom: Float, e: TripEngine) {
        val limit = e.trip?.route?.limitAt(e.kmNow) ?: Double.NaN
        val v = if (e.speed.isNaN()) 0.0 else e.speed
        val color = if (limit.isNaN() || v <= limit + 3) Ink.TEXT else if (v > limit + 15) Ink.RED else Ink.AMBER
        val b = RectF(x, bottom - 74 * dp, x + (if (limit.isNaN()) 78 else 136) * dp, bottom)
        fill(c, b, Ink.PANEL)
        p.textAlign = Paint.Align.CENTER
        text(33f, color, true)
        c.drawText(if (e.speed.isNaN()) "–" else "${Math.round(v)}", b.left + 39 * dp, b.top + 42 * dp, p)
        text(12.5f, Ink.DIM, false)
        c.drawText("km/h", b.left + 39 * dp, b.top + 60 * dp, p)
        if (!limit.isNaN()) {
            val s = RectF(b.left + 80 * dp, b.top + 9 * dp, b.right - 10 * dp, b.bottom - 9 * dp)
            p.color = 0xFFFFFFFF.toInt()
            c.drawRoundRect(s, 6 * dp, 6 * dp, p)
            if (Ink.light && Ink.theme == Theme.STANDARD) {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2 * dp
                p.color = Ink.TEXT
                c.drawRoundRect(s, 6 * dp, 6 * dp, p)
                p.style = Paint.Style.FILL
            }
            text(10f, 0xFF101820.toInt(), true)
            c.drawText("MAX", s.centerX(), s.top + 16 * dp, p)
            text(22f, 0xFF101820.toInt(), true)
            c.drawText("${limit.toInt()}", s.centerX(), s.top + 40 * dp, p)
        }
        p.textAlign = Paint.Align.LEFT
    }

    /** The time here and at home, while they differ. Its bottom right corner is at [right], [bottom]. */
    fun clocks(c: Canvas, right: Float, bottom: Float, k: TripEngine.Clocks) {
        val b = RectF(right - CLOCKS * dp, bottom - 74 * dp, right, bottom)
        fill(c, b, Ink.PANEL)
        for ((i, s) in listOf("Here" to k.here, "Home" to k.home).withIndex()) {
            val y = b.top + (31 + 25 * i) * dp
            text(12.5f, Ink.DIM, false)
            c.drawText(s.first, b.left + 12 * dp, y, p)
            text(15f, Ink.TEXT, true)
            p.textAlign = Paint.Align.RIGHT
            fitText(s.second, (CLOCKS - 62) * dp)
            c.drawText(s.second, b.right - 10 * dp, y, p)
            p.textAlign = Paint.Align.LEFT
        }
    }

    /** A card, in the theme's shape. [end] is the colour it runs to on the right. */
    private fun fill(c: Canvas, b: RectF, color: Int, end: Int = color) {
        val k = Ink.theme.colours
        p.style = Paint.Style.FILL
        p.color = color
        if (end != color) p.shader = LinearGradient(b.left, b.top, b.right, b.bottom, color, end, Shader.TileMode.CLAMP)
        outline(b, k?.shape ?: Shape.ROUND)
        c.drawPath(path, p)
        p.shader = null
        if (k == null) return
        val trim = k.trim[Math.floorMod((b.left + b.top * 3).toInt() / 40, k.trim.size)].toInt()
        val lit = color == Ink.CARD || color == Ink.THEN
        if (k.shape == Shape.LCARS) {
            // A bar down the side, with an elbow over the top of a tall one. The turn is a solid block of colour already.
            if (lit) return
            p.color = trim
            c.save()
            c.clipPath(path)
            c.drawRect(b.left, b.top, b.left + 7 * dp, b.bottom, p)
            if (b.height() > 100 * dp) c.drawRect(b.left, b.top, b.right, b.top + 4 * dp, p)
            c.restore()
            return
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = (if (k.shape == Shape.ROUND) 1.5f else 1.2f) * dp
        p.color = trim
        if (!lit || k.shape == Shape.SQUARE) c.drawPath(path, p)
        p.style = Paint.Style.FILL
    }

    private fun outline(b: RectF, shape: Shape) {
        path.reset()
        when (shape) {
            Shape.ROUND -> path.addRoundRect(b, 12 * dp, 12 * dp, Path.Direction.CW)
            Shape.SQUARE -> path.addRoundRect(b, 2 * dp, 2 * dp, Path.Direction.CW)
            // Round on the outside, square on the inside.
            Shape.LCARS -> (min(b.height() / 2, 20 * dp)).let { path.addRoundRect(b, floatArrayOf(it, it, 4 * dp, 4 * dp, 4 * dp, 4 * dp, it, it), Path.Direction.CW) }
            Shape.CUT -> {
                val n = 14 * dp
                path.moveTo(b.left, b.top)
                path.lineTo(b.right, b.top)
                path.lineTo(b.right, b.bottom - n)
                path.lineTo(b.right - n, b.bottom)
                path.lineTo(b.left, b.bottom)
                path.close()
            }
        }
    }

    fun message(c: Canvas, box: RectF, title: String, body: String) {
        p.textAlign = Paint.Align.CENTER
        text(22f, Ink.TEXT, true)
        fitText(title, box.width() - 30 * dp)
        c.drawText(title, box.centerX(), box.centerY() - 8 * dp, p)
        text(15f, Ink.DIM, false)
        fitText(body, box.width() - 30 * dp)
        c.drawText(body, box.centerX(), box.centerY() + 20 * dp, p)
        p.textAlign = Paint.Align.LEFT
    }

    fun pill(c: Canvas, x: Float, y: Float, s: String) {
        text(14f, Ink.TEXT, false)
        val w = p.measureText(s) + 20 * dp
        r.set(x, y, x + w, y + 28 * dp)
        p.color = Ink.PANEL
        c.drawRoundRect(r, 14 * dp, 14 * dp, p)
        p.color = Ink.TEXT
        c.drawText(s, x + 10 * dp, y + 19 * dp, p)
    }

    private fun panel(c: Canvas, box: RectF) {
        fill(c, box, Ink.PANEL)
    }

    private fun text(sp: Float, color: Int, strong: Boolean) {
        p.style = Paint.Style.FILL
        p.textSize = sp * dp
        p.color = color
        p.typeface = (if (strong) bold else plain)[Ink.theme.ordinal]
        p.textScaleX = Ink.theme.colours?.squeeze ?: 1f
    }

    private fun fitText(s: String, room: Float) {
        val w = p.measureText(s)
        if (w > room && w > 0) p.textSize *= max(.6f, room / w)
    }
}

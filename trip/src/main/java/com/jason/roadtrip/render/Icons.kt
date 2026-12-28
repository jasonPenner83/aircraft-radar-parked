package com.jason.roadtrip.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.jason.roadtrip.core.Move
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Sky
import com.jason.roadtrip.core.StopKind

object Ink {
    /** Set by the car screen while it draws in the light colours. Everything else is dark. */
    var light = false
    /** Set by the car screen while it draws. A theme's colours go before light and dark. */
    var theme = Theme.STANDARD

    private inline fun of(dark: Long, bright: Long, themed: Palette.() -> Long) =
        (theme.colours?.themed() ?: if (light) bright else dark).toInt()

    val BG get() = of(0xFF0E1620, 0xFFF3F1EC) { bg }
    val PANEL get() = of(0xF0121C27, 0xF5FFFFFF) { panel }
    val LINE get() = of(0xFF2A3947, 0xFFD5DCE3) { line }
    val TEXT get() = of(0xFFF2F6FA, 0xFF17212B) { text }
    val DIM get() = of(0xFFA9B8C6, 0xFF52616F) { dim }
    val ROUTE get() = of(0xFF4FB3FF, 0xFF1A73E8) { route }
    val AMBER get() = of(0xFFFFC24B, 0xFFB86200) { amber }
    val RED get() = of(0xFFFF6B5E, 0xFFC5221F) { red }
    val GREEN get() = of(0xFF5FD48A, 0xFF137A3A) { green }
    /** The edge of the route, and around dots on it. */
    val EDGE get() = of(0xFF08111A, 0xFF0D3F78) { edge }
    /** The arrow on the truck's dot. */
    val ARROW get() = of(0xFFFFFFFF, 0xFF0D3F78) { 0xFFFFFFFF }
    val CLOUD get() = of(0xFFB9C5D0, 0xFF7F8F9E) { 0xFFB9C5D0 }
    val SNOW get() = of(0xFFFFFFFF, 0xFF4A90C8) { 0xFFFFFFFF }
    val MOON get() = of(0xFFDCE6F0, 0xFF5C6B8A) { 0xFFDCE6F0 }
    /** The turn card, the strip under it, and the words on them. */
    val CARD get() = of(0xFF0E7A4E, 0xFF0E7A4E) { card }
    val CARD_END get() = of(0xFF0E7A4E, 0xFF0E7A4E) { cardEnd }
    val THEN get() = of(0xFF0A5939, 0xFF0A5939) { then }
    val ON_CARD get() = of(0xFFFFFFFF, 0xFFFFFFFF) { onCard }
    val ON_CARD_DIM get() = of(0xFFD3F0E1, 0xFFD3F0E1) { onCardDim }
    val ON_THEN get() = of(0xFFFFFFFF, 0xFFFFFFFF) { onThen }
    /** The turn above the detailed view. */
    val BAR get() = of(0xF0173A57, 0xF0173A57) { card }
    val BAR_SOON get() = of(0xFF1D5F94, 0xFF1D5F94) { card }
    val ON_BAR get() = of(0xFFF2F6FA, 0xFFF2F6FA) { onCardDim }

    fun risk(r: Risk?) = when (r) {
        Risk.SEVERE -> RED
        Risk.CAUTION -> AMBER
        else -> ROUTE
    }
}

/** Small drawings used on the map, the timeline and the phone's trip list. (cx, cy) centre, s = size. */
object Icons {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val r = RectF()

    fun sky(c: Canvas, sky: Sky, day: Boolean, cx: Float, cy: Float, s: Float) {
        when (sky) {
            Sky.CLEAR -> if (day) sun(c, cx, cy, s * .5f) else moon(c, cx, cy, s * .42f)
            Sky.PARTLY -> {
                if (day) sun(c, cx + s * .16f, cy - s * .16f, s * .34f) else moon(c, cx + s * .2f, cy - s * .16f, s * .27f)
                cloud(c, cx - s * .04f, cy + s * .1f, s * .8f, if (Ink.light && Ink.theme == Theme.STANDARD) Ink.CLOUD else 0xFFD5DEE6.toInt())
            }
            Sky.CLOUDY -> cloud(c, cx, cy, s, Ink.CLOUD)
            Sky.FOG -> {
                cloud(c, cx, cy - s * .14f, s * .85f, Ink.CLOUD)
                stroke(Ink.CLOUD, s * .07f)
                for (i in 0..1) c.drawLine(cx - s * .36f, cy + s * (.26f + i * .16f), cx + s * .36f, cy + s * (.26f + i * .16f), p)
            }
            Sky.RAIN, Sky.ICE -> {
                cloud(c, cx, cy - s * .14f, s * .9f, Ink.CLOUD)
                stroke(if (sky == Sky.ICE) Ink.RED else if (Ink.light && Ink.theme == Theme.STANDARD) Ink.SNOW else 0xFF6EC1FF.toInt(), s * .08f)
                for (i in -1..1) c.drawLine(cx + i * s * .22f + s * .05f, cy + s * .22f, cx + i * s * .22f - s * .04f, cy + s * .44f, p)
            }
            Sky.SNOW -> {
                cloud(c, cx, cy - s * .14f, s * .9f, Ink.CLOUD)
                fill(Ink.SNOW)
                for (i in -1..1) c.drawCircle(cx + i * s * .24f, cy + s * (if (i == 0) .42f else .29f), s * .07f, p)
            }
            Sky.STORM -> {
                cloud(c, cx, cy - s * .14f, s * .9f, Ink.CLOUD)
                fill(Ink.AMBER)
                path.reset()
                path.moveTo(cx + s * .06f, cy + s * .06f)
                path.lineTo(cx - s * .14f, cy + s * .32f)
                path.lineTo(cx, cy + s * .32f)
                path.lineTo(cx - s * .06f, cy + s * .52f)
                path.lineTo(cx + s * .16f, cy + s * .24f)
                path.lineTo(cx + s * .02f, cy + s * .24f)
                path.close()
                c.drawPath(path, p)
            }
        }
    }

    private fun fill(color: Int) {
        p.style = Paint.Style.FILL
        p.color = color
    }

    private fun stroke(color: Int, w: Float) {
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = w
        p.color = color
    }

    private fun sun(c: Canvas, cx: Float, cy: Float, rad: Float) {
        fill(Ink.AMBER)
        c.drawCircle(cx, cy, rad * .55f, p)
        stroke(Ink.AMBER, rad * .16f)
        for (i in 0 until 8) {
            val a = i * Math.PI / 4
            val x = Math.cos(a).toFloat()
            val y = Math.sin(a).toFloat()
            c.drawLine(cx + x * rad * .75f, cy + y * rad * .75f, cx + x * rad * .95f, cy + y * rad * .95f, p)
        }
    }

    private fun moon(c: Canvas, cx: Float, cy: Float, rad: Float) {
        fill(Ink.MOON)
        path.reset()
        path.addCircle(cx, cy, rad, Path.Direction.CW)
        val cut = Path().apply { addCircle(cx + rad * .5f, cy - rad * .3f, rad * .85f, Path.Direction.CW) }
        path.op(cut, Path.Op.DIFFERENCE)
        c.drawPath(path, p)
    }

    private fun cloud(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        fill(color)
        c.drawCircle(cx - s * .2f, cy + s * .06f, s * .19f, p)
        c.drawCircle(cx + s * .02f, cy - s * .08f, s * .25f, p)
        c.drawCircle(cx + s * .24f, cy + s * .08f, s * .17f, p)
        r.set(cx - s * .22f, cy, cx + s * .26f, cy + s * .25f)
        c.drawRoundRect(r, s * .1f, s * .1f, p)
    }

    /** One of the driver's own stops. */
    fun own(c: Canvas, k: StopKind, cx: Float, cy: Float, s: Float, color: Int, hole: Int) = when (k) {
        StopKind.PASS -> pin(c, cx, cy, s * 1.1f, color, hole)
        StopKind.BREAK -> cup(c, cx, cy, s, color)
        StopKind.FUEL -> pump(c, cx, cy, s, color, hole)
        StopKind.FAST_FOOD -> burger(c, cx, cy, s, color)
        StopKind.RESTAURANT -> meal(c, cx, cy, s, color)
        StopKind.NIGHT -> bed(c, cx, cy, s * 1.07f, color)
    }

    fun burger(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        fill(color)
        r.set(cx - s * .4f, cy - s * .38f, cx + s * .4f, cy + s * .22f)
        c.drawArc(r, 180f, 180f, true, p)
        r.set(cx - s * .42f, cy, cx + s * .42f, cy + s * .11f)
        c.drawRect(r, p)
        r.set(cx - s * .4f, cy + s * .19f, cx + s * .4f, cy + s * .38f)
        c.drawRoundRect(r, s * .08f, s * .08f, p)
    }

    fun meal(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        stroke(color, s * .08f)
        for (i in -1..1) c.drawLine(cx + s * (-.2f + i * .12f), cy - s * .42f, cx + s * (-.2f + i * .12f), cy - s * .14f, p)
        c.drawLine(cx - s * .32f, cy - s * .12f, cx - s * .08f, cy - s * .12f, p)
        c.drawLine(cx - s * .2f, cy - s * .12f, cx - s * .2f, cy + s * .42f, p)
        c.drawLine(cx + s * .2f, cy - s * .42f, cx + s * .2f, cy + s * .42f, p)
        fill(color)
        r.set(cx + s * .06f, cy - s * .44f, cx + s * .34f, cy + s * .06f)
        c.drawOval(r, p)
    }

    fun warn(c: Canvas, cx: Float, cy: Float, s: Float, color: Int, hole: Int) {
        fill(color)
        path.reset()
        path.moveTo(cx, cy - s * .44f)
        path.lineTo(cx + s * .5f, cy + s * .42f)
        path.lineTo(cx - s * .5f, cy + s * .42f)
        path.close()
        c.drawPath(path, p)
        stroke(hole, s * .1f)
        c.drawLine(cx, cy - s * .12f, cx, cy + s * .12f, p)
        c.drawPoint(cx, cy + s * .28f, p)
    }

    /** The arrow for a turn. */
    fun turn(c: Canvas, m: Move, cx: Float, cy: Float, s: Float, color: Int, hole: Int) {
        when (m) {
            Move.ARRIVE -> return flag(c, cx, cy, s * .9f, color)
            Move.STOP -> return pin(c, cx, cy, s, color, hole)
            else -> Unit
        }
        val w = s * .13f
        stroke(color, w)
        path.reset()
        if (m == Move.UTURN) {
            path.moveTo(cx + s * .22f, cy + s * .42f)
            path.lineTo(cx + s * .22f, cy - s * .12f)
            path.cubicTo(cx + s * .22f, cy - s * .5f, cx - s * .22f, cy - s * .5f, cx - s * .22f, cy - s * .12f)
            path.lineTo(cx - s * .22f, cy + s * .08f)
            c.drawPath(path, p)
            return head(c, cx - s * .22f, cy + s * .3f, 180f, s, color)
        }
        if (m == Move.ROUNDABOUT) {
            c.drawCircle(cx, cy + s * .04f, s * .19f, p)
            c.drawLine(cx, cy + s * .23f, cx, cy + s * .44f, p)
            c.drawLine(cx, cy - s * .15f, cx, cy - s * .22f, p)
            return head(c, cx, cy - s * .46f, 0f, s, color)
        }
        if (m == Move.MERGE) {
            c.drawLine(cx - s * .28f, cy + s * .42f, cx, cy + s * .08f, p)
            c.drawLine(cx + s * .28f, cy + s * .42f, cx, cy + s * .08f, p)
        }
        // Up the stem, then out at the turn's own angle. A sharp turn starts higher to leave room.
        val a = Math.toRadians(m.angle.toDouble())
        val sin = Math.sin(a).toFloat()
        val cos = Math.cos(a).toFloat()
        val bx = cx - sin * s * .2f
        val by = cy + s * (if (cos < -.1f) -.2f else if (cos < .9f) 0f else .08f)
        val tx = bx + sin * s * .3f
        val ty = by - cos * s * .3f
        path.moveTo(bx, if (m == Move.MERGE) by else cy + s * .44f)
        path.lineTo(bx, by)
        path.lineTo(tx, ty)
        c.drawPath(path, p)
        head(c, tx + sin * s * .22f, ty - cos * s * .22f, m.angle, s, color)
    }

    /** An arrowhead with its tip at (x, y), pointing [deg] clockwise from up. */
    private fun head(c: Canvas, x: Float, y: Float, deg: Float, s: Float, color: Int) {
        fill(color)
        c.save()
        c.rotate(deg, x, y)
        path.reset()
        path.moveTo(x, y)
        path.lineTo(x - s * .2f, y + s * .26f)
        path.lineTo(x + s * .2f, y + s * .26f)
        path.close()
        c.drawPath(path, p)
        c.restore()
    }

    fun pump(c: Canvas, cx: Float, cy: Float, s: Float, color: Int, hole: Int) {
        fill(color)
        r.set(cx - s * .36f, cy - s * .42f, cx + s * .12f, cy + s * .42f)
        c.drawRoundRect(r, s * .06f, s * .06f, p)
        fill(hole)
        r.set(cx - s * .26f, cy - s * .31f, cx + s * .02f, cy - s * .06f)
        c.drawRect(r, p)
        stroke(color, s * .09f)
        path.reset()
        path.moveTo(cx + s * .12f, cy + s * .02f)
        path.lineTo(cx + s * .22f, cy + s * .02f)
        path.lineTo(cx + s * .22f, cy + s * .3f)
        path.lineTo(cx + s * .37f, cy + s * .3f)
        path.lineTo(cx + s * .37f, cy - s * .16f)
        path.lineTo(cx + s * .24f, cy - s * .32f)
        c.drawPath(path, p)
    }

    fun cup(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        fill(color)
        r.set(cx - s * .36f, cy - s * .28f, cx + s * .18f, cy + s * .26f)
        c.drawRoundRect(r, s * .12f, s * .12f, p)
        stroke(color, s * .09f)
        r.set(cx + s * .06f, cy - s * .18f, cx + s * .38f, cy + s * .12f)
        c.drawArc(r, -90f, 180f, false, p)
        c.drawLine(cx - s * .36f, cy + s * .4f, cx + s * .2f, cy + s * .4f, p)
    }

    fun bed(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        stroke(color, s * .1f)
        c.drawLine(cx - s * .4f, cy - s * .3f, cx - s * .4f, cy + s * .34f, p)
        c.drawLine(cx + s * .4f, cy + s * .02f, cx + s * .4f, cy + s * .34f, p)
        c.drawLine(cx - s * .4f, cy + s * .16f, cx + s * .4f, cy + s * .16f, p)
        fill(color)
        c.drawCircle(cx - s * .22f, cy - s * .05f, s * .11f, p)
        r.set(cx - s * .06f, cy - s * .16f, cx + s * .42f, cy + s * .12f)
        c.drawRoundRect(r, s * .1f, s * .1f, p)
    }

    fun pin(c: Canvas, cx: Float, cy: Float, s: Float, color: Int, hole: Int) {
        fill(color)
        path.reset()
        path.moveTo(cx - s * .27f, cy - s * .04f)
        path.lineTo(cx, cy + s * .46f)
        path.lineTo(cx + s * .27f, cy - s * .04f)
        path.close()
        c.drawPath(path, p)
        c.drawCircle(cx, cy - s * .14f, s * .29f, p)
        fill(hole)
        c.drawCircle(cx, cy - s * .14f, s * .11f, p)
    }

    fun flag(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        stroke(color, s * .1f)
        c.drawLine(cx - s * .26f, cy - s * .42f, cx - s * .26f, cy + s * .42f, p)
        fill(color)
        path.reset()
        path.moveTo(cx - s * .2f, cy - s * .42f)
        path.lineTo(cx + s * .36f, cy - s * .2f)
        path.lineTo(cx - s * .2f, cy + s * .04f)
        path.close()
        c.drawPath(path, p)
    }
}

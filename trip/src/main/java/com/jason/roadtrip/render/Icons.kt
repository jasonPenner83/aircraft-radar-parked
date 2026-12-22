package com.jason.roadtrip.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Sky

object Ink {
    const val BG = 0xFF0E1620.toInt()
    const val PANEL = 0xF0121C27.toInt()
    const val LINE = 0xFF2A3947.toInt()
    const val TEXT = 0xFFF2F6FA.toInt()
    const val DIM = 0xFFA9B8C6.toInt()
    const val ROUTE = 0xFF4FB3FF.toInt()
    const val AMBER = 0xFFFFC24B.toInt()
    const val RED = 0xFFFF6B5E.toInt()
    const val GREEN = 0xFF5FD48A.toInt()
    const val FUEL = 0xFFFFFFFF.toInt()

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
                cloud(c, cx - s * .04f, cy + s * .1f, s * .8f, 0xFFD5DEE6.toInt())
            }
            Sky.CLOUDY -> cloud(c, cx, cy, s, 0xFFB9C5D0.toInt())
            Sky.FOG -> {
                cloud(c, cx, cy - s * .14f, s * .85f, 0xFFB9C5D0.toInt())
                stroke(0xFFB9C5D0.toInt(), s * .07f)
                for (i in 0..1) c.drawLine(cx - s * .36f, cy + s * (.26f + i * .16f), cx + s * .36f, cy + s * (.26f + i * .16f), p)
            }
            Sky.RAIN, Sky.ICE -> {
                cloud(c, cx, cy - s * .14f, s * .9f, 0xFFB9C5D0.toInt())
                stroke(if (sky == Sky.ICE) Ink.RED else 0xFF6EC1FF.toInt(), s * .08f)
                for (i in -1..1) c.drawLine(cx + i * s * .22f + s * .05f, cy + s * .22f, cx + i * s * .22f - s * .04f, cy + s * .44f, p)
            }
            Sky.SNOW -> {
                cloud(c, cx, cy - s * .14f, s * .9f, 0xFFB9C5D0.toInt())
                fill(0xFFFFFFFF.toInt())
                for (i in -1..1) c.drawCircle(cx + i * s * .24f, cy + s * (if (i == 0) .42f else .29f), s * .07f, p)
            }
            Sky.STORM -> {
                cloud(c, cx, cy - s * .14f, s * .9f, 0xFFB9C5D0.toInt())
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
        fill(0xFFDCE6F0.toInt())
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

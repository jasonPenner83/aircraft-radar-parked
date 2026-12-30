package com.jason.roadtrip.render

import android.graphics.Canvas
import android.graphics.RectF
import com.jason.roadtrip.Ahead
import com.jason.roadtrip.Fuel
import com.jason.roadtrip.Hunt
import com.jason.roadtrip.Saved
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.Versus
import com.jason.roadtrip.Whereabouts
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Stop
import com.jason.roadtrip.core.StopKind

/** A list over the map: a title, rows, and maybe a button. [heads] name the columns on the right. */
class Panel(
    val title: String, val lines: List<Line>, val color: Int = Ink.DIM, val heads: List<String> = emptyList(), val button: String? = null,
    /** One short row each, for name and value. */
    val slim: Boolean = false,
) {
    /** [cols] are the right-hand columns: a word or number, and something small under it. [key] says what a tap on the row means. */
    class Line(val title: String, val sub: String = "", val cols: List<Pair<String, String>> = emptyList(), val color: Int = Ink.TEXT, val subColor: Int = Ink.DIM,
        val key: Any? = null, val icon: ((Canvas, Float, Float, Float) -> Unit)? = null)

    /** Taps on the title and the button. */
    enum class Tap { MORE, BUTTON, AGAIN }

    /** What each list shows. Only words and numbers here; the drawing is in [TripRenderer.panel]. */
    companion object {
        /** "Wed 3:40 PM SK" as the time over the day and the zone. */
        private fun time(said: String): Pair<String, String> {
            val bare = TripRenderer.short(said)
            val parts = bare.split(" ", limit = 3)
            return parts.take(2).joinToString(" ") to listOfNotNull(said.substringBefore(' ').takeIf { said != bare }, parts.getOrNull(2)).joinToString(" ")
        }

        fun stops(e: TripEngine, icon: (Stop?) -> (Canvas, Float, Float, Float) -> Unit): Panel {
            val t = e.trip ?: return Panel("No trip planned", emptyList())
            val both = e.driving && Versus.known
            return Panel("Stops ahead", e.stopTimes().map { s ->
                val stay = s.stop?.let { if (it.night) " · overnight" else " · ${it.minutes} min stop" } ?: ""
                val was = Versus.plannedAt(s.stop?.lat ?: t.dest.lat, s.stop?.lon ?: t.dest.lon)
                val now = time(e.timeAt(s.mine ?: s.limit, s.km))
                Line(s.stop?.let { it.name.ifEmpty { it.town.ifEmpty { it.kind } } } ?: t.dest.name, "${Math.round(s.km - e.kmNow)} km$stay",
                    if (both) listOf(was?.let { time(e.timeAt(it, s.km)) } ?: ("added" to ""), now) else listOf(now), key = s.stop, icon = icon(s.stop))
            }, heads = if (both) listOf("Plan", "Now") else listOf("Arrival"))
        }

        /** The trips planned on the phone, the open one first. */
        fun trips(e: TripEngine): Panel {
            val open = e.trip
            val l = e.saved.sortedBy { if (it.id == open?.id) 0 else 1 }
            val bad = e.error?.takeIf { open == null }
            return Panel(bad ?: if (open == null && l.isNotEmpty()) "Which trip?" else "Trips", l.map { s ->
                val now = s.id == open?.id
                val leave = if (now) (if (e.driving) "driving" else if (e.paused) "paused" else "open") to "now"
                    else if (s.depart > e.now()) time(e.time(s.depart, java.util.TimeZone.getDefault().getOffset(s.depart * 1000) / 1000)) else null
                Line(s.title, s.detail, listOfNotNull(leave), if (now) Ink.GREEN else Ink.TEXT, key = s) { c, cx, cy, d -> Icons.flag(c, cx, cy, 22 * d, if (now) Ink.GREEN else Ink.TEXT) }
            }.ifEmpty { listOf(Line("No saved trips yet", "Plan one in Road Trip on your phone, or search here")) }, if (bad != null) Ink.RED else if (open == null) Ink.TEXT else Ink.DIM)
        }

        /** The open trip in a few lines, to look over before leaving. */
        fun summary(e: TripEngine): Panel {
            e.opening?.let { return Panel("Opening $it", listOf(Line(e.busy ?: "One moment")), Ink.TEXT) }
            val t = e.trip ?: return Panel(e.error ?: "No trip planned", emptyList(), if (e.error != null) Ink.RED else Ink.DIM, button = "Trips")
            val p = e.plan ?: return Panel(t.dest.name, emptyList())
            val name = e.saved.firstOrNull { it.id == t.id }?.title ?: t.dest.name
            val km = t.route.totalKm
            fun at(k: Double, x: Long) = time(e.timeAt(e.etaOf(k, x), k))
            fun mark(f: (Canvas, Float, Float, Float) -> Unit): (Canvas, Float, Float, Float) -> Unit = { c, cx, cy, d -> f(c, cx, cy, 22 * d) }
            val l = ArrayList<Line>()
            val night = p.stops.firstOrNull { it.night && it.km > e.kmNow }
            if (night != null) l += Line("Tonight: ${night.name.ifEmpty { night.town }}", "${Math.round(night.km - e.kmNow)} km", listOf(at(night.km, night.eta)),
                icon = mark { c, x, y, s -> Icons.own(c, StopKind.NIGHT, x, y, s, Ink.TEXT, Ink.PANEL) })
            val leave = if (e.driving || p.startEpoch <= e.now() + 60) "Leaving now" else "Leaving ${e.timeAt(p.startEpoch, e.kmNow)}"
            l += Line("Arrive at ${t.dest.name}", Ahead.spareText(p) ?: leave, listOf(at(km, p.arrival)), subColor = if ((p.spare ?: 0) < 0) Ink.RED else Ink.DIM,
                icon = mark { c, x, y, s -> Icons.flag(c, x, y, s, Ink.GREEN) })
            val road = p.arrival - p.startEpoch - p.stops.filter { it.night }.sumOf { it.minutes * 60L }
            l += Line("${Math.round(km - e.kmNow)} km", if (p.stopMinutes > 0) "with ${e.hm(p.stopMinutes * 60.0)} of stops" else "no stops", listOf(e.hm(road.toDouble()) to ""),
                icon = mark { c, x, y, s -> Icons.cup(c, x, y, s, Ink.TEXT) })
            val gap = e.startGapKm()
            if (gap > 5) l += Line("Starts ${Math.round(gap)} km from here", "The road is worked out again once you're moving", color = Ink.AMBER,
                icon = mark { c, x, y, s -> Icons.warn(c, x, y, s, Ink.AMBER, Ink.PANEL) })
            val all = Ahead.weatherList(e)
            // The worst of it, the nearest first.
            val bad = all.filter { it.warning != null && it.wx != null }.maxByOrNull { it.wx!!.risk.ordinal }
            val end = all.lastOrNull()?.wx
            if (bad != null) l += Line(bad.name, "In ${Math.round(bad.km - e.kmNow)} km, for ${Math.round(bad.warning!!.to - bad.km).coerceAtLeast(1)} km", listOf((bad.wx?.temp ?: "") to bad.time),
                Ink.risk(bad.wx!!.risk), icon = mark { c, x, y, s -> Icons.warn(c, x, y, s, Ink.risk(bad.wx.risk), Ink.PANEL) })
            else if (end != null) l += Line("No bad weather in the forecast", "${end.label} when you arrive", listOf(end.temp to ""),
                icon = { c, cx, cy, d -> Icons.sky(c, end.sky, end.day, cx, cy, 26 * d) })
            else l += Line("No forecast yet", icon = mark { c, x, y, s -> Icons.warn(c, x, y, s, Ink.DIM, Ink.PANEL) })
            val shut = t.report?.roads?.filter { it.closed && it.to > e.kmNow } ?: emptyList()
            if (shut.isNotEmpty()) l += Line("A closure is reported", "In ${Math.round((shut[0].from - e.kmNow).coerceAtLeast(0.0))} km. Check 511 for the detour.", color = Ink.RED,
                icon = mark { c, x, y, s -> Icons.warn(c, x, y, s, Ink.RED, Ink.PANEL) })
            val (said, how) = Fuel.verdict(e)
            val pct = e.fuelPct()?.toInt()
            val tank = when (how) { 0 -> Ink.GREEN; 1 -> Ink.AMBER; else -> Ink.RED }
            l += Line(if (how == 2) "Needs a fill-up on the way" else if (how == 1) "Fuel will be tight" else "Enough fuel to get there", said.substringAfter(": ", said).replaceFirstChar { it.uppercase() } , listOfNotNull(pct?.let { "$it%" to "" }),
                icon = mark { c, x, y, s -> Icons.pump(c, x, y, s, tank, Ink.PANEL) })
            return Panel(name, l, Ink.TEXT, button = if (e.driving) "Whole route" else "Trips")
        }

        fun weather(e: TripEngine): Panel = Panel("Weather when you get there", Ahead.weatherList(e).map { s ->
            val x = s.wx
            val away = Math.round(s.km - e.kmNow)
            // A warning says what it's like in its name, so the wind goes beside it.
            val said = if (x == null) "No forecast yet" else if (s.warning != null) "gusts ${x.gustKmh.toInt()} km/h" else x.label
            Line(s.name, s.warning?.let { (if (away < 1) "Here" else "In $away km") + ", for ${Math.round(it.to - s.km).coerceAtLeast(1)} km" } ?: "$away km · ${s.time}",
                listOf((x?.temp ?: "") to said), if (s.warning != null) Ink.risk(x!!.risk) else Ink.TEXT) { c, cx, cy, d ->
                if (s.warning != null) Icons.warn(c, cx, cy, 24 * d, Ink.risk(x!!.risk), Ink.BG) else if (x != null) Icons.sky(c, x.sky, x.day, cx, cy, 26 * d)
            }
        }, button = "All ahead")

        fun info(e: TripEngine) = Panel("Info", Whereabouts.lines(e).map { Line(it.name, cols = listOf(it.value to ""), color = Ink.DIM) }, slim = true)

        /** Where to rest. [asked] when the app brought it up. */
        fun rest(e: TripEngine, asked: Boolean): Panel = Panel(
            if (asked) "How are you doing? ${e.hm(e.sinceBreakSec)} since a break" else "Where do you want to rest?",
            e.restSpots().map { (km, p) ->
                val plan = e.plan!!.etaAt(km)
                Line(p.name, listOfNotNull("${Math.round(km - e.kmNow)} km", p.detail.ifEmpty { null }?.takeIf { it != p.name }).joinToString(" · "),
                    listOf(time(e.timeAt(if (e.driving) e.now() + e.secTo(km).toLong() else plan, km))), key = p) { c, cx, cy, d -> Icons.cup(c, cx, cy, 22 * d, Ink.TEXT) }
            }.ifEmpty { listOf(Line("No place to stop is mapped nearby")) },
            if (asked) Ink.TEXT else Ink.DIM, button = if (asked) "I'm good" else null)

        /** What was looked for along the road ahead. The button goes to another part of it. */
        fun find(e: TripEngine, icon: (StopKind) -> (Canvas, Float, Float, Float) -> Unit): Panel {
            val name = Hunt.what?.name ?: ""
            val l = Hunt.shown(e)
            val lines = if (Hunt.hits == null) listOf(Line("Looking along the road ahead"))
                else if (Hunt.failed) listOf(Line("Search isn't answering", "Check the signal, then tap here to try again", key = Tap.AGAIN))
                else l.map { h ->
                    val at = time(e.timeAt(Hunt.eta(e, h.km), h.km))
                    Line(h.title(), listOf("${Math.round(h.km - e.kmNow)} km", if (Hunt.measuring && h.addsMin == null) "…" else h.offText(), h.street()).filter { it.isNotEmpty() }.joinToString(" · "),
                        listOf(listOf(at.first, at.second).filter { it.isNotEmpty() }.joinToString(" ") to "in ${e.hm((Hunt.eta(e, h.km) - (if (e.driving) e.now() else e.plan?.startEpoch ?: e.now())).toDouble())}"),
                        key = h, icon = icon(com.jason.roadtrip.net.Search.kindOf(h.place)))
                }.ifEmpty { listOf(Line("Nothing here", "Tap the button above to look at another part of the road")) }
            return Panel(name, lines, Ink.TEXT, button = Hunt.label(e, Hunt.where))
        }

        fun fuel(e: TripEngine): Panel {
            val (said, how) = Fuel.verdict(e)
            return Panel(said, Fuel.stations(e).map { s ->
                val left = if (s.inReach) "${s.leftPct.toInt()}% left" else "out of reach"
                Line(listOf(s.place.name, s.place.detail).filter { it.isNotEmpty() }.joinToString(", "), "${Math.round(s.km - e.kmNow)} km · ${s.offText()}",
                    listOf(time(e.timeAt(e.now() + e.secTo(s.km).toLong(), s.km)).let { it.first + (if (it.second.isEmpty()) "" else " ${it.second}") } to left),
                    subColor = Ink.DIM, key = s) { c, cx, cy, d -> Icons.pump(c, cx, cy, 22 * d, if (s.inReach) Ink.TEXT else Ink.RED, Ink.PANEL) }
            }.ifEmpty { listOf(Line("No stations are mapped ahead")) },
                when (how) { 0 -> Ink.GREEN; 1 -> Ink.AMBER; else -> Ink.RED }, button = "Filled up")
        }
    }
}

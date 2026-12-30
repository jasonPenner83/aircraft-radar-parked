package com.jason.roadtrip.car

import com.jason.roadtrip.Ahead
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Stop

/**
 * The truck's gauge cluster draws one arrow, one short line of text and one distance, from the next turn an app
 * reports. On a long stretch that turn takes turns with what else is coming up: the next stop, and bad weather or
 * a closed road. The distance always belongs to the line it's beside.
 */
object Cluster {
    /** [km] is where along the route the line is about. */
    class Line(val text: String, val km: Double)

    /** From here to the turn, only the turn shows. */
    const val TURN_KM = 10.0
    /** How far ahead a warning shows. */
    const val WARN_KM = 100.0
    /** Seconds each line stays. */
    const val STAY = 8L
    /** How much text fits isn't known. "Victoria Avenue" took about half the box on Jason's F-150. */
    const val MAX = 26

    /** What to show now instead of the next turn, or null for the turn itself. */
    fun line(e: TripEngine): Line? {
        if (!e.clusterInfo) return null
        val turn = e.nextTurn() ?: return null
        if (turn.km - e.kmNow < TURN_KM) return null
        val l = lines(e)
        val n = (e.now() / STAY % (2 * maxOf(l.size, 1))).toInt()
        // Every other one is the turn.
        return if (n % 2 == 0) null else l.getOrNull(n / 2)
    }

    /** Everything worth a line, the stop first. */
    fun lines(e: TripEngine): List<Line> {
        val t = e.trip ?: return emptyList()
        val p = e.plan ?: return emptyList()
        val out = ArrayList<Line>()
        val s = p.stops.firstOrNull { it.km > e.kmNow + 1 }
        if (s != null) out += Line(fit("${what(s)} ", s.town.ifEmpty { s.name }, " " + e.timeAt(e.etaOf(s.km, s.eta), s.km)), s.km)
        else out += Line(fit("", t.dest.name, " " + e.timeAt(e.etaOf(t.route.totalKm, p.arrival), t.route.totalKm)), t.route.totalKm)
        t.report?.roads?.filter { it.risk == Risk.SEVERE && it.from > e.kmNow && it.from - e.kmNow < WARN_KM }?.minByOrNull { it.from }
            ?.let { out += Line(if (it.closed) "Road closed in" else "Bad road in", it.from) }
        Ahead.warnings(e).firstOrNull { it.from - e.kmNow < WARN_KM }?.let {
            out += if (it.from > e.kmNow) Line("${it.wx.label} in", it.from) else Line("${it.wx.label} ends in", it.to)
        }
        return out
    }

    private fun what(s: Stop) = if (s.night) "Sleep" else if (s.fuel) "Fuel" else "Stop"

    /** Shortens the name, never the time. */
    private fun fit(before: String, name: String, after: String): String {
        val room = MAX - before.length - after.length
        return before + (if (name.length <= room) name else name.take(maxOf(room - 1, 3)).trimEnd() + ".") + after
    }
}

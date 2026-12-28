package com.jason.roadtrip

import com.jason.roadtrip.core.Itinerary
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Road
import com.jason.roadtrip.core.Stop
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.core.Wx
import com.jason.roadtrip.core.WxPoint

/** Stops, weather and arrival merged into one list, in the order you'll meet them. */
object Ahead {
    enum class Kind { START, FUEL, BREAK, STOP, NIGHT, WEATHER, ROAD, ARRIVE }

    class Item(
        val kind: Kind, val km: Double, val time: String, val name: String,
        val title: String, val detail: String, val wx: Wx?, val nav: LatLon?,
        /** The planned fuel or break stop behind this line, which can be skipped. */
        val stop: Stop? = null,
        /** Set on the driver's own stops. */
        val own: StopKind? = null,
        val road: Road? = null,
    )

    fun roadTitle(r: Road) = when {
        r.closed -> "Road closed"
        r.event -> "Incident"
        r.title.startsWith("travel", true) -> r.title.lowercase().replaceFirstChar { it.uppercase() }
        else -> "Road ${r.title.lowercase()}"
    }

    fun roadText(e: TripEngine, r: Road): String {
        val t = e.trip ?: return ""
        val bits = ArrayList<String>()
        if (r.more.isNotEmpty()) bits += r.more.joinToString(", ").lowercase().replaceFirstChar { it.uppercase() }.trimEnd('.').let { if (r.event) r.more.joinToString(", ").replaceFirstChar { c -> c.uppercase() }.trimEnd('.') else it }
        val km = r.to - maxOf(r.from, e.kmNow)
        val near = com.jason.roadtrip.core.Planner.townNear(t.towns, r.from)
        bits += listOfNotNull(
            r.road.ifEmpty { null }, if (near.isEmpty()) null else if (km >= 2) "from near $near" else "near $near",
            if (km >= 2) "for ${km.toInt()} km" else null,
        ).joinToString(" ").replaceFirstChar { it.uppercase() }
        if (r.updated > 0) bits += "Reported " + if (r.updated % 86400 == 0L) java.time.LocalDate.ofEpochDay(r.updated / 86400).format(java.time.format.DateTimeFormatter.ofPattern("MMM d", java.util.Locale.CANADA)).replace(".", "")
            else e.time(r.updated, t.offsetAt(r.from))
        return bits.filter { it.isNotEmpty() }.joinToString(". ") + "."
    }

    /** A town coming up, and when you'd be there. */
    class Spot(val km: Double, val name: String, val time: String, val detail: String)

    /** Towns ahead to pick a meal, break or bed in: the bigger ones, spread out along the way. */
    fun spots(e: TripEngine, kind: StopKind, max: Int): List<Spot> {
        val t = e.trip ?: return emptyList()
        val p = e.plan ?: return emptyList()
        val apart = if (kind == StopKind.NIGHT) 50 else 20
        val ahead = t.towns.filter { it.km > e.kmNow + 3 && it.km < t.route.totalKm - 3 && it.offKm < 5 && it.rank <= 2 }
        val out = ArrayList<Pair<Double, String>>()
        for (rank in 0..2) for (x in ahead.filter { it.rank == rank }) {
            // On the move, sooner matters more than bigger.
            if (e.driving && kind != StopKind.NIGHT && x.km > e.kmNow + 350 && rank > 0) continue
            if (out.size < max && out.none { Math.abs(it.first - x.km) < apart }) out += x.km to x.name
        }
        if (out.isEmpty()) {
            var km = e.kmNow + 50
            while (km < t.route.totalKm - 10 && out.size < max) {
                out += km to "km ${(km - e.kmNow).toInt()}"
                km += 50
            }
        }
        return out.sortedBy { it.first }.map { (km, name) ->
            val time = e.time(p.etaAt(km), t.offsetAt(km))
            Spot(km, name, time, "Around $time, in ${(km - e.kmNow).toInt()} km")
        }
    }

    /** A message about when you'll be there, for the driver to send. */
    fun shareText(e: TripEngine): String? {
        val t = e.trip ?: return null
        val p = e.plan ?: return null
        val at = e.time(p.arrival, t.offsetAt(t.route.totalKm))
        return if (e.driving) "On my way to ${t.dest.name}, ${(t.route.totalKm - e.kmNow).toInt()} km to go. I should be there around $at."
        else "I'm driving to ${t.dest.name} and should be there around $at."
    }

    /** "40 min to spare", "12 min late", or null when there's no set time. */
    fun spareText(p: Itinerary): String? = p.spare?.let {
        if (it >= 0) "${TripEngine.hm(it.toDouble())} to spare" else "${TripEngine.hm(-it.toDouble())} late"
    }

    /** What skipping does. */
    fun skipText(s: Stop) = if (s.fuel) "Fuel moves to another station if you still need it" else "The next break is timed from here"

    private fun wxText(x: Wx) = buildString {
        append(x.temp).append(", ").append(x.label)
        if (x.feelsC < x.tempC - 4) append(", feels ").append(Wx.deg(x.feelsC)).append("°")
        if (x.gustKmh >= 40) append(", gusts ").append(x.gustKmh.toInt())
    }

    private fun fill(e: TripEngine, s: Stop) = if (!s.fuel) "" else
        " Fill up${if (s.pump.isNotEmpty()) " at ${s.pump} next door" else ""}, about ${s.litres.toInt()} L (${e.money(s.litres * e.settings.price)})."

    fun all(e: TripEngine): List<Item> {
        val t = e.trip ?: return emptyList()
        val p = e.plan ?: return emptyList()
        val out = ArrayList<Item>()
        val off = { km: Double -> t.offsetAt(km) }
        for (s in p.stops) {
            if (s.km < e.kmNow) continue
            val time = e.time(s.eta, off(s.km))
            val name = listOf(s.name, s.town).filter { it.isNotEmpty() }.joinToString(", ")
            if (s.night) {
                val go = s.eta + s.minutes * 60L
                val am = t.wxNear(s.km)?.at(go)
                out += Item(Kind.NIGHT, s.km, time, name, "$time  Sleep ${if (t.towns.any { it.name == s.name }) "in" else "at"} $name",
                    "In ${(s.km - e.kmNow).toInt()} km, ${s.arrivePct}% fuel left.${fill(e, s)} Leave ${e.time(go, off(s.km))}" +
                        (if (am != null) ", ${wxText(am)}" else ""), t.wxNear(s.km)?.at(s.eta), LatLon(s.lat, s.lon), own = StopKind.NIGHT)
                continue
            }
            if (s.own != null) {
                out += Item(Kind.STOP, s.km, time, name, "$time  $name",
                    "${s.kind}, in ${(s.km - e.kmNow).toInt()} km, ${s.minutes} min stop, ${s.arrivePct}% fuel left.${fill(e, s)}",
                    t.wxNear(s.km)?.at(s.eta), LatLon(s.lat, s.lon), own = s.own)
                continue
            }
            val bits = ArrayList<String>()
            bits += "in ${(s.km - e.kmNow).toInt()} km"
            if (s.fuel) bits += "${s.arrivePct}% left, about ${s.litres.toInt()} L (${e.money(s.litres * e.settings.price)})"
            bits += "${s.minutes} min stop"
            if (s.fuel && s.open24) bits += "open 24 h"
            out += Item(if (s.fuel) Kind.FUEL else Kind.BREAK, s.km, time, name, "$time  $name",
                "${s.kind}, ${bits.joinToString(", ")}", t.wxNear(s.km)?.at(s.eta), LatLon(s.lat, s.lon), s)
        }
        for (v in t.vias) {
            if (!v.stop || v.kind != StopKind.PASS || v.km < e.kmNow) continue
            // The route goes right up to a planned stop: one line is enough.
            if (p.stops.any { it.lat == v.lat && it.lon == v.lon }) continue
            val eta = p.etaAt(v.km)
            val time = e.time(eta, off(v.km))
            out += Item(Kind.STOP, v.km, time, v.name, "$time  ${v.name}", "Your stop, in ${(v.km - e.kmNow).toInt()} km",
                t.wxNear(v.km)?.at(eta), LatLon(v.lat, v.lon), own = StopKind.PASS)
        }
        for (r in t.report?.roads ?: emptyList()) {
            if (r.risk == Risk.OK || r.to < e.kmNow) continue
            val at = maxOf(r.from, e.kmNow)
            val time = e.time(p.etaAt(at), off(at))
            out += Item(Kind.ROAD, at, time, roadTitle(r), "$time  ${roadTitle(r)}", roadText(e, r), null, null, road = r)
        }
        for ((i, w) in t.wx.withIndex()) {
            if (w.km < e.kmNow || i == t.wx.size - 1) continue
            out += weather(e, w, p.etaAt(w.km)) ?: continue
        }
        val at = p.arrival
        val last = t.wx.lastOrNull()
        val x = last?.at(at)
        val time = e.time(at, off(t.route.totalKm))
        val dark = if (x != null && !x.day) " You'll arrive in the dark." else ""
        val detail = if (x == null) "Too far ahead for a forecast" else "${wxText(x)}. ${last.outlook(at)}.$dark"
        val spare = spareText(p)?.let { "$it. " } ?: ""
        out += Item(Kind.ARRIVE, t.route.totalKm, time, t.dest.name, "$time  Arrive ${t.dest.name}", spare + detail, x, LatLon(t.dest.lat, t.dest.lon))
        return out.sortedBy { it.km }
    }

    /** A stretch where the weather needs care. */
    class Warning(val from: Double, val to: Double, val wx: Wx)

    /** What to watch for from here on, for the hour the truck gets there. Each reaches half-way to the next forecast. */
    fun warnings(e: TripEngine): List<Warning> {
        val t = e.trip ?: return emptyList()
        val p = e.plan ?: return emptyList()
        val out = ArrayList<Warning>()
        for ((i, w) in t.wx.withIndex()) {
            val a = if (i == 0) 0.0 else (t.wx[i - 1].km + w.km) / 2
            val b = if (i == t.wx.size - 1) t.route.totalKm else (w.km + t.wx[i + 1].km) / 2
            if (b <= e.kmNow) continue
            val x = w.at(p.etaAt(maxOf(w.km, e.kmNow))) ?: continue
            if (x.risk == Risk.OK) continue
            val last = out.lastOrNull()
            if (last != null && last.to == a && last.wx.label == x.label)
                out[out.size - 1] = Warning(last.from, b, if (x.gustKmh > last.wx.gustKmh) x else last.wx)
            else out += Warning(a, b, x)
        }
        return out
    }

    /** The warning to put in front of the driver: from 30 km before it starts until 10 km in. */
    fun entering(e: TripEngine): Warning? =
        if (!e.driving) null else warnings(e).filter { it.from - 30 <= e.kmNow && e.kmNow <= it.from + 10 }.maxByOrNull { it.wx.risk }

    /** One line of the weather list: a stop, the destination, or a [warning]. [wx] is null past the forecast. */
    class WxLine(val km: Double, val name: String, val time: String, val wx: Wx?, val stop: Stop?, val warning: Warning?)

    /** Weather only where it matters: at the stops, on arrival, and where there's a warning. */
    fun weatherList(e: TripEngine): List<WxLine> {
        val t = e.trip ?: return emptyList()
        val p = e.plan ?: return emptyList()
        val out = ArrayList<WxLine>()
        for (s in p.stops) if (s.km > e.kmNow)
            out += WxLine(s.km, s.name.ifEmpty { s.town.ifEmpty { s.kind } }, e.time(s.eta, t.offsetAt(s.km)), t.wxNear(s.km)?.at(s.eta), s, null)
        for (w in warnings(e)) {
            val at = maxOf(w.from, e.kmNow)
            out += WxLine(at, w.wx.label, e.time(p.etaAt(at), t.offsetAt(at)), w.wx, null, w)
        }
        out.sortBy { it.km }
        val end = t.route.totalKm
        return out + WxLine(end, t.dest.name, e.time(p.arrival, t.offsetAt(end)), t.wx.lastOrNull()?.at(p.arrival), null, null)
    }

    private fun weather(e: TripEngine, w: WxPoint, eta: Long): Item? {
        val x = w.at(eta) ?: return null
        val time = e.time(eta, w.utcOffsetSec)
        val now = w.at(e.now())?.let { if (it.label != x.label) " (now ${it.label.lowercase()}, ${it.temp})" else "" } ?: ""
        return Item(Kind.WEATHER, w.km, time, w.name, "$time  ${w.name}", wxText(x) + now, x, null)
    }

    /**
     * The phone list: every stop, plus weather only where it changes, so a long clear stretch is
     * one line instead of ten.
     */
    fun forPhone(e: TripEngine): List<Item> {
        val out = ArrayList<Item>()
        var prev: Wx? = null
        var prevKm = -1e9
        for (i in all(e)) {
            if (i.kind == Kind.WEATHER) {
                val x = i.wx!!
                val same = prev != null && x.label == prev.label && Math.abs(x.tempC - prev.tempC) < 6 && i.km - prevKm < 250
                if (same) continue
                prev = x
                prevKm = i.km
            }
            out += i
        }
        return out
    }

    /** Six rows is the most Android Auto shows on the move: next stops, the worst weather, arrival. */
    fun forCar(e: TripEngine): List<Item> {
        val a = all(e)
        if (a.isEmpty()) return a
        val stops = a.filter { it.kind == Kind.FUEL || it.kind == Kind.BREAK || it.kind == Kind.STOP || it.kind == Kind.NIGHT }
            .let { l -> (l.take(3) + l.filter { it.kind == Kind.NIGHT }.take(1)).distinct() }
        val roads = a.filter { it.road != null }.sortedByDescending { it.road!!.risk }.take(5 - stops.size).take(if (a.any { it.road?.risk == Risk.SEVERE }) 2 else 1)
        val room = 5 - stops.size - roads.size
        val wx = ArrayList<Item>()
        for (i in a.filter { it.kind == Kind.WEATHER && it.wx!!.risk != Risk.OK }.sortedByDescending { it.wx!!.risk }) {
            if (wx.size < room && wx.none { it.wx!!.label == i.wx!!.label && Math.abs(it.km - i.km) < 200 }) wx += i
        }
        if (wx.isEmpty() && room > 0) a.filter { it.kind == Kind.WEATHER }.let { l -> l.getOrNull(l.size / 2)?.let { wx += it } }
        return (stops + roads + wx + a.last()).sortedBy { it.km }
    }
}

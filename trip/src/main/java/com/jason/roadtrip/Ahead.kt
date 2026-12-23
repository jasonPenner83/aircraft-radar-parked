package com.jason.roadtrip

import com.jason.roadtrip.core.Itinerary
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Stop
import com.jason.roadtrip.core.Wx
import com.jason.roadtrip.core.WxPoint

/** Stops, weather and arrival merged into one list, in the order you'll meet them. */
object Ahead {
    enum class Kind { START, FUEL, BREAK, STOP, NIGHT, WEATHER, ARRIVE }

    class Item(
        val kind: Kind, val km: Double, val time: String, val name: String,
        val title: String, val detail: String, val wx: Wx?, val nav: LatLon?,
        /** The planned fuel or break stop behind this line, which can be skipped. */
        val stop: Stop? = null,
    )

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
                out += Item(Kind.NIGHT, s.km, time, name, "$time  Sleep in $name",
                    "In ${(s.km - e.kmNow).toInt()} km, ${s.arrivePct}% fuel left. Leave ${e.time(go, off(s.km))}" +
                        (if (am != null) ", ${wxText(am)}" else ""), t.wxNear(s.km)?.at(s.eta), LatLon(s.lat, s.lon))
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
            if (!v.stop || v.night || v.km < e.kmNow) continue
            val eta = p.etaAt(v.km)
            val time = e.time(eta, off(v.km))
            out += Item(Kind.STOP, v.km, time, v.name, "$time  ${v.name}", "Your stop, in ${(v.km - e.kmNow).toInt()} km",
                t.wxNear(v.km)?.at(eta), LatLon(v.lat, v.lon))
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
        val room = 5 - stops.size
        val wx = ArrayList<Item>()
        for (i in a.filter { it.kind == Kind.WEATHER && it.wx!!.risk != Risk.OK }.sortedByDescending { it.wx!!.risk }) {
            if (wx.size < room && wx.none { it.wx!!.label == i.wx!!.label && Math.abs(it.km - i.km) < 200 }) wx += i
        }
        if (wx.isEmpty()) a.filter { it.kind == Kind.WEATHER }.let { l -> l.getOrNull(l.size / 2)?.let { wx += it } }
        return (stops + wx + a.last()).sortedBy { it.km }
    }
}

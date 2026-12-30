package com.jason.roadtrip

import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.net.Place
import org.json.JSONArray
import org.json.JSONObject

/**
 * A trip kept for later: where it goes and which way. Weather, stations and road reports aren't kept,
 * because they're looked up fresh when it's opened. [start] null means wherever the phone is.
 */
data class Saved(
    val id: Long, val name: String, val dest: Place, val start: Place? = null, val vias: List<Via> = emptyList(),
    /** 0 = whenever it's opened. */
    val depart: Long = 0,
    val arriveBy: Long = 0,
) {
    val title get() = name.ifEmpty { dest.name }

    /** What sets it apart in a list. */
    val detail: String get() = listOfNotNull(
        start?.let { "From ${it.name}" },
        if (name.isEmpty()) null else "To ${dest.name}",
        vias.filter { it.stop }.joinToString(", ") { it.name }.ifEmpty { null }?.let { "By way of $it" },
    ).joinToString(". ").ifEmpty { dest.detail }

    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("dest", placeJson(dest)).put("start", start?.let { placeJson(it) })
        .put("vias", Edits.json(vias)).put("depart", depart).put("by", arriveBy)

    companion object {
        fun of(o: JSONObject) = Saved(o.getLong("id"), o.optString("name"), placeOf(o.getJSONObject("dest")),
            o.optJSONObject("start")?.let { placeOf(it) }, Edits.vias(o.getJSONArray("vias")), o.optLong("depart"), o.optLong("by"))
    }
}

/** Changes to the list of places a trip goes through. */
object Edits {
    fun json(l: List<Via>) = JSONArray(l.map { JSONArray().put(it.name).put(it.lat).put(it.lon).put(it.stop).put(it.km).put(it.kind.name).put(it.past) })

    fun vias(a: JSONArray): List<Via> = (0 until a.length()).map { i ->
        a.getJSONArray(i).let { Via(it.getString(0), it.getDouble(1), it.getDouble(2), it.getBoolean(3), it.getDouble(4), kind(it.optString(5)), it.optBoolean(6)) }
    }

    /** Older files say true or false for "overnight" here. */
    private fun kind(s: String) = if (s == "true") StopKind.NIGHT else StopKind.entries.firstOrNull { it.name == s } ?: StopKind.PASS

    /** Puts [v] where it lengthens the trip least. */
    fun add(vias: List<Via>, v: Via, from: LatLon, to: LatLon): List<Via> {
        val line = listOf(from) + vias.map { LatLon(it.lat, it.lon) } + to
        val p = LatLon(v.lat, v.lon)
        val i = (0 until line.size - 1).minByOrNull { Geo.km(line[it], p) + Geo.km(p, line[it + 1]) - Geo.km(line[it], line[it + 1]) } ?: 0
        return vias.toMutableList().apply { add(i, v) }
    }

    /**
     * Swaps the stop [v] with the one before it ([by] -1) or after it (1). Points that shaped the road
     * between them go, because they'd now send the truck back and forth.
     */
    fun move(vias: List<Via>, v: Via, by: Int): List<Via> {
        val stops = vias.filter { it.stop }
        val a = stops.indexOf(v)
        val b = a + by
        if (a < 0 || b !in stops.indices) return vias
        val first = minOf(a, b)
        val from = if (first == 0) 0 else vias.indexOf(stops[first - 1]) + 1
        val to = if (first + 2 < stops.size) vias.indexOf(stops[first + 2]) else vias.size
        return vias.subList(0, from) + stops[first + 1] + stops[first] + vias.subList(to, vias.size)
    }

    /** Replaces the points that shape leg [leg] (0 = up to the first stop) with [through]. */
    fun shape(vias: List<Via>, leg: Int, through: List<LatLon>): List<Via> {
        val out = ArrayList<Via>()
        var at = 0
        val points = through.map { Via("", it.lat, it.lon, false) }
        if (leg == 0) out += points
        for (v in vias) {
            if (!v.stop) {
                if (at != leg) out += v
                continue
            }
            out += v
            if (++at == leg) out += points
        }
        return out
    }
}

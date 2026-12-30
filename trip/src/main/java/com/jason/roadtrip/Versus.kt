package com.jason.roadtrip

import com.jason.roadtrip.core.Geo
import org.json.JSONArray
import org.json.JSONObject

/**
 * The plan as it was when the drive began, to hold the arrival against. Comparing with the road still ahead can't
 * show what was won or lost: that always runs down to nothing by the end.
 */
object Versus {
    /** One place in the first plan and when the truck was meant to be there. */
    class At(val lat: Double, val lon: Double, val eta: Long)

    private class Start(val key: String, val made: Long, val arrival: Long, val stopMin: Int, val at: List<At>)

    /** A drive that's done. The times are ready to read, in the zone of the place. */
    class Drive(val trip: Long, val to: String, val day: String, val planned: String, val arrived: String, val lateMin: Int, val stoppedMin: Int)

    private var start: Start? = null
    /** Time spent standing still, except at lights and in traffic. */
    private var stoppedSec = 0.0
    var drives: List<Drive> = emptyList(); private set

    val known get() = start != null

    /** Today's end: tonight's bed or the destination. Another one needs another plan to hold it against. */
    private fun key(e: TripEngine): String? {
        val t = e.trip ?: return null
        val bed = e.plan?.stops?.firstOrNull { it.night && it.km > e.kmNow }
        return if (bed != null) "${bed.name} ${bed.lat} ${bed.lon}" else "${t.dest.name} ${t.dest.lat} ${t.dest.lon}"
    }

    /** Minutes of stops still ahead today, fill-ups without a station included. */
    private fun ahead(e: TripEngine): Int {
        val end = e.dayEnd()
        return e.plan!!.let { it.stops + it.waits }.filter { it.km > e.kmNow && it.km < end && !it.night }.sumOf { it.minutes }
    }

    /** Remembers the plan, unless there already is one for today's end. */
    internal fun begin(e: TripEngine) {
        val t = e.trip ?: return
        val p = e.plan ?: return
        val k = key(e) ?: return
        if (start?.key == k) return
        val end = e.dayEnd()
        stoppedSec = 0.0
        start = Start(k, e.now(), p.etaAt(end), ahead(e), p.stops.map { At(it.lat, it.lon, it.eta) } + At(t.dest.lat, t.dest.lon, p.arrival))
    }

    /** "Start drive" was pressed at [km]. After a pause on the road the plan stays; a new day or trip gets a new one. */
    internal fun starting(km: Double) {
        if (km < 1 || TripEngine.now() - (start?.made ?: 0) > 14 * 3600) clear()
    }

    internal fun clear() {
        start = null
        stoppedSec = 0.0
    }

    /** The truck has stood still for [total] seconds, the last [dt] of them new. */
    internal fun stopped(total: Double, dt: Double) {
        if (total >= 180) stoppedSec += if (total - dt < 180) total else dt
    }

    /** [lateSec] is behind the plan, or ahead of it below zero. [addedMin] is how much longer the stops are than planned. */
    class Now(val lateSec: Long, val addedMin: Int)

    fun now(e: TripEngine): Now? {
        val s = start ?: return null
        val p = e.plan ?: return null
        if (!e.driving) return null
        val end = e.dayEnd()
        return Now(e.etaOf(end, p.etaAt(end)) - s.arrival, Math.round(stoppedSec / 60).toInt() + ahead(e) - s.stopMin)
    }

    /** Two short lines for beside the arrival, such as "20 min behind" and "25 min of added stops". */
    fun words(e: TripEngine): Pair<String, String>? {
        val n = now(e) ?: return null
        val min = Math.round(n.lateSec / 60.0)
        val main = if (min == 0L) "On plan" else e.hm(Math.abs(min) * 60.0) + if (min > 0) " behind" else " ahead"
        val under = if (n.addedMin >= 5) "${e.hm(n.addedMin * 60.0)} of added stops"
            else if (n.addedMin <= -5) "${e.hm(-n.addedMin * 60.0)} less stopping"
            else if (min == 0L) "as at the start" else if (min > 0) "the plan" else "of the plan"
        return main to under
    }

    /** When the first plan had the truck at a place, or null for one that was added since. */
    fun plannedAt(lat: Double, lon: Double): Long? = start?.at?.firstOrNull { Geo.km(it.lat, it.lon, lat, lon) < .3 }?.eta

    /** Keeps how the drive went, at the end of the day's driving. */
    internal fun log(e: TripEngine, arrived: Long) {
        val s = start ?: return
        val t = e.trip ?: return
        val km = e.kmNow
        val to = e.plan?.stops?.firstOrNull { it.night && Math.abs(it.km - km) < 20 }?.name ?: t.dest.name
        val day = java.time.Instant.ofEpochSecond(arrived + t.offsetAt(km, arrived)).atOffset(java.time.ZoneOffset.UTC)
            .format(java.time.format.DateTimeFormatter.ofPattern("MMM d", java.util.Locale.CANADA)).replace(".", "")
        drives = (listOf(Drive(t.id, to, day, e.timeAt(s.arrival, km), e.timeAt(arrived, km), Math.round((arrived - s.arrival) / 60.0).toInt(),
            Math.round(stoppedSec / 60).toInt())) + drives).take(30)
    }

    /** The last drive of a saved trip in one line. */
    fun last(trip: Long): String? = drives.firstOrNull { it.trip == trip }?.let {
        "${it.day} to ${it.to}: planned ${it.planned}, arrived ${it.arrived}" + if (it.stoppedMin > 0) ", ${TripEngine.hm(it.stoppedMin * 60.0)} stopped" else ""
    }

    internal fun json(): JSONObject? = start?.let { s ->
        JSONObject().put("key", s.key).put("made", s.made).put("arrival", s.arrival).put("stops", s.stopMin).put("stopped", stoppedSec)
            .put("at", JSONArray(s.at.map { JSONArray().put(it.lat).put(it.lon).put(it.eta) }))
    }

    internal fun read(o: JSONObject?) {
        clear()
        if (o == null) return
        val a = o.getJSONArray("at")
        start = Start(o.getString("key"), o.getLong("made"), o.getLong("arrival"), o.getInt("stops"),
            (0 until a.length()).map { i -> a.getJSONArray(i).let { At(it.getDouble(0), it.getDouble(1), it.getLong(2)) } })
        stoppedSec = o.getDouble("stopped")
    }

    internal fun drivesJson() = JSONArray(drives.map {
        JSONArray().put(it.trip).put(it.to).put(it.day).put(it.planned).put(it.arrived).put(it.lateMin).put(it.stoppedMin)
    }).toString()

    internal fun readDrives(s: String?) {
        val a = JSONArray(s ?: return)
        drives = (0 until a.length()).map { i -> a.getJSONArray(i).let { Drive(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getInt(5), it.getInt(6)) } }
    }
}

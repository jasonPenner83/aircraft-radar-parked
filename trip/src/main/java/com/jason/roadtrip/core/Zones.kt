package com.jason.roadtrip.core

import java.time.Instant
import java.time.ZoneId

/**
 * Time zones along the way. Several provinces stopped changing their clocks in 2026, and a phone or a weather service
 * with an older list of zones would still turn them back in November, so those are written down here.
 */
object Zones {
    /** 2026-11-01, when the clocks would have gone back. From then on: hours from UTC, all year. */
    private const val SINCE = 1793516400L
    private val fixed = mapOf(
        // Manitoba, and the part of Ontario next to it.
        "America/Winnipeg" to -5, "America/Rainy_River" to -5, "America/Rainy_Rivers" to -5, "Canada/Central" to -5,
        "America/Edmonton" to -6, "America/Yellowknife" to -6, "America/Inuvik" to -6, "Canada/Mountain" to -6,
        "America/Vancouver" to -7, "Canada/Pacific" to -7,
        // Never changed.
        "America/Regina" to -6, "America/Swift_Current" to -6,
    )

    private class Place(val short: String, val name: String)
    private val named = mapOf(
        "America/Vancouver" to Place("BC", "British Columbia"), "America/Edmonton" to Place("AB", "Alberta"),
        "America/Regina" to Place("SK", "Saskatchewan"), "America/Swift_Current" to Place("SK", "Saskatchewan"),
        "America/Winnipeg" to Place("MB", "Manitoba"), "America/Toronto" to Place("ET", "Eastern"),
        "America/Halifax" to Place("AT", "Atlantic"), "America/St_Johns" to Place("NT", "Newfoundland"),
        "America/Chicago" to Place("CT", "Central"), "America/Denver" to Place("MT", "Mountain"),
        "America/New_York" to Place("ET", "Eastern"), "America/Los_Angeles" to Place("PT", "Pacific"),
    )

    /** What can be picked as home. */
    val homes = listOf("America/Vancouver", "America/Edmonton", "America/Regina", "America/Winnipeg", "America/Toronto", "America/Halifax", "America/St_Johns")

    /** Seconds from UTC in [zone] at a moment. */
    fun offset(zone: String, epoch: Long): Int? {
        fixed[zone]?.let { if (epoch >= SINCE || zone == "America/Regina" || zone == "America/Swift_Current") return it * 3600 }
        return runCatching { ZoneId.of(zone).rules.getOffset(Instant.ofEpochSecond(epoch)).totalSeconds }.getOrNull()
    }

    /** A couple of letters to put behind a time, such as SK. */
    fun short(zone: String, epoch: Long): String = named[zone]?.short ?: offset(zone, epoch)?.let(::utc) ?: ""

    /** "Manitoba time". The usual names mislead now that Manitoba keeps the hours of Eastern Standard Time. */
    fun name(zone: String) = "${named[zone]?.name ?: zone.substringAfterLast('/').replace('_', ' ')} time"

    fun utc(sec: Int): String {
        val m = kotlin.math.abs(sec) / 60
        return "UTC" + (if (sec < 0) "−" else "+") + (m / 60) + if (m % 60 == 0) "" else ":%02d".format(m % 60)
    }

    /**
     * The prairies by their borders, which are nearly straight lines. That puts the change at the border itself, while
     * the nearest forecast can be from an hour down the road. Null elsewhere.
     */
    fun at(p: LatLon): String? {
        if (p.lat < 49.0 || p.lat > 60.0) return null
        // Manitoba's western border leans west as it goes north.
        val west = -101.36 - (p.lat - 49) * .058
        return when {
            p.lon >= -95.15 -> null
            p.lon >= west -> "America/Winnipeg"
            p.lon >= -110.005 -> "America/Regina"
            p.lon >= -114.0 -> "America/Edmonton"
            else -> null
        }
    }
}

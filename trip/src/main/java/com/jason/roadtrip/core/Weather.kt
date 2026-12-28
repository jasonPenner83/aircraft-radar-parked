package com.jason.roadtrip.core

import kotlin.math.abs
import kotlin.math.roundToInt

enum class Sky { CLEAR, PARTLY, CLOUDY, FOG, RAIN, ICE, SNOW, STORM }

enum class Risk { OK, CAUTION, SEVERE }

/** Conditions at one place for one hour. */
data class Wx(
    val code: Int,
    val tempC: Double,
    val feelsC: Double,
    val snowCm: Double,
    val rainMm: Double,
    val snowDepthM: Double,
    val visM: Double,
    val windKmh: Double,
    val gustKmh: Double,
    val day: Boolean,
) {
    val sky: Sky
        get() = when (code) {
            0, 1 -> Sky.CLEAR
            2 -> Sky.PARTLY
            3 -> Sky.CLOUDY
            45, 48 -> Sky.FOG
            56, 57, 66, 67 -> Sky.ICE
            in 71..77, 85, 86 -> Sky.SNOW
            in 95..99 -> Sky.STORM
            in 51..82 -> Sky.RAIN
            else -> Sky.CLOUDY
        }

    private val blowingSnow get() = tempC < 0 && gustKmh >= 50 && (snowDepthM >= 0.03 || snowCm > 0)

    /** The one thing worth knowing for driving, or null when nothing stands out. */
    val hazard: Pair<Risk, String>?
        get() = when {
            sky == Sky.ICE -> Risk.SEVERE to "Freezing rain"
            snowCm >= 2 -> Risk.SEVERE to "Heavy snow"
            visM < 1000 -> Risk.SEVERE to if (sky == Sky.SNOW) "Whiteout risk" else "Dense fog"
            blowingSnow && gustKmh >= 70 -> Risk.SEVERE to "Blowing snow"
            gustKmh >= 90 -> Risk.SEVERE to "Dangerous wind"
            sky == Sky.STORM -> Risk.CAUTION to "Thunderstorm"
            blowingSnow -> Risk.CAUTION to "Blowing snow risk"
            sky == Sky.SNOW -> Risk.CAUTION to "Snow"
            sky == Sky.RAIN && tempC <= 1 -> Risk.CAUTION to "Rain near freezing"
            rainMm >= 4 -> Risk.CAUTION to "Heavy rain"
            visM < 3000 -> Risk.CAUTION to "Poor visibility"
            gustKmh >= 60 -> Risk.CAUTION to "Strong gusts"
            feelsC <= -35 -> Risk.CAUTION to "Extreme cold"
            else -> null
        }

    val risk get() = hazard?.first ?: Risk.OK

    val label: String
        get() = hazard?.second ?: when (sky) {
            Sky.CLEAR -> if (day) "Sunny" else "Clear"
            Sky.PARTLY -> "Partly cloudy"
            Sky.CLOUDY -> "Cloudy"
            Sky.FOG -> "Fog"
            Sky.RAIN -> "Rain"
            Sky.ICE -> "Freezing rain"
            Sky.SNOW -> "Snow"
            Sky.STORM -> "Thunderstorm"
        }

    val temp get() = "${deg(tempC)}°"

    companion object {
        /** Whole degrees with a proper minus sign and no "-0". */
        fun deg(c: Double): String = c.roundToInt().let { if (it < 0) "−${-it}" else "$it" }
    }
}

/** Hourly forecast for one spot on the route. */
class WxPoint(
    val km: Double,
    val name: String,
    val utcOffsetSec: Int,
    val times: LongArray,
    val hours: List<Wx?>,
    /** Such as America/Regina. Empty in trips saved by older versions. */
    val zone: String = "",
) {
    fun named(n: String) = WxPoint(km, n, utcOffsetSec, times, hours, zone)

    /** Forecast for the hour closest to [epochSec], or null when it's beyond the forecast. */
    fun at(epochSec: Long): Wx? {
        if (times.isEmpty()) return null
        var i = times.binarySearch(epochSec)
        if (i < 0) {
            val hi = (-i - 1).coerceAtMost(times.size - 1)
            val lo = (hi - 1).coerceAtLeast(0)
            i = if (abs(times[lo] - epochSec) <= abs(times[hi] - epochSec)) lo else hi
        }
        return if (abs(times[i] - epochSec) > 5400) null else hours[i]
    }

    /** What the next [n] hours after [epochSec] hold, in one line. */
    fun outlook(epochSec: Long, n: Int = 12): String {
        val h = (0..n).mapNotNull { k -> at(epochSec + k * 3600L)?.let { k to it } }
        if (h.isEmpty()) return ""
        val now = h.first().second
        val low = h.minOf { it.second.tempC }
        val high = h.maxOf { it.second.tempC }
        val worse = h.firstOrNull { it.first > 0 && it.second.risk > now.risk }
        val range = "${Wx.deg(low)}° to ${Wx.deg(high)}° over the next $n h"
        return if (worse != null) "${worse.second.label} about ${worse.first} h after you arrive. $range"
        else if (now.risk != Risk.OK && h.last().second.risk == Risk.OK) "Clearing up later. $range"
        else "No big change after you arrive. $range"
    }
}

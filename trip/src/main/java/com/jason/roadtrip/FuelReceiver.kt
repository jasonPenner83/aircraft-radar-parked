package com.jason.roadtrip

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Takes the truck's fuel level from Home Assistant, sent through its companion app as a broadcast:
 * `pct` (0-100) and `at` (when the truck reported it, seconds since 1970). The companion app decides
 * the extras' types itself, so they're read as text.
 */
class FuelReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != ACTION) return
        @Suppress("DEPRECATION")
        fun num(k: String) = i.extras?.get(k)?.toString()?.trim()?.toDoubleOrNull()
        val pct = num("pct") ?: return
        TripEngine.init(c)
        TripEngine.truckReading(pct, num("at")?.toLong() ?: TripEngine.now())
    }

    companion object {
        const val ACTION = "com.jason.roadtrip.FUEL"
    }
}

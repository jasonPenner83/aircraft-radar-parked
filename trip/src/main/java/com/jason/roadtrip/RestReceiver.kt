package com.jason.roadtrip

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat

/** The answers to "How are you doing?" when it was asked in a notification. */
class RestReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        TripEngine.init(c)
        NotificationManagerCompat.from(c).cancel(102)
        val said = if (i.action == SOON) TripEngine.restSoon() else return
        Toast.makeText(c, said, Toast.LENGTH_LONG).show()
        // Android Auto doesn't show a phone's toasts, so say where as well.
        TripEngine.onAlert?.invoke(Alert(2, "Rest added", said, R.drawable.ic_cup, null))
    }

    companion object {
        const val SOON = "com.jason.roadtrip.REST_SOON"
        const val GOOD = "com.jason.roadtrip.REST_GOOD"
    }
}

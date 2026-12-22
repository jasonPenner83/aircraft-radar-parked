package com.jason.roadtrip

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarPendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.jason.roadtrip.car.TripCarAppService
import com.jason.roadtrip.core.LatLon

/**
 * Follows the drive while Google Maps has the screen, and raises the fuel, break and weather
 * reminders. They pop up over whatever Android Auto is showing.
 */
class DriveService : Service() {
    private val update = {
        if (!TripEngine.driving) stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TripEngine.init(this)
        channels(this)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, QUIET)
            .setSmallIcon(R.drawable.ic_nav)
            .setContentTitle("Road Trip is following your drive")
            .setContentText("Fuel, break and weather reminders are on")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try {
            startForeground(9, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // Android refused a background start. The car screen still tracks while it's showing.
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            TripEngine.onAlert = { show(applicationContext, it) }
            TripEngine.acquireGps()
            TripEngine.listen(update)
        }
        if (!TripEngine.driving) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        if (running) {
            running = false
            TripEngine.unlisten(update)
            TripEngine.releaseGps()
        }
        super.onDestroy()
    }

    companion object {
        private const val QUIET = "drive"
        private const val ALERTS = "reminders"

        var running = false
            private set

        fun start(c: Context) {
            // Android 14+ refuses a location service without the permission.
            if (!TripEngine.hasLocationPermission()) return
            runCatching { c.startForegroundService(Intent(c, DriveService::class.java)) }
        }

        private fun channels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(QUIET, "Following a drive", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(ALERTS, "Fuel, break and weather reminders", NotificationManager.IMPORTANCE_HIGH))
        }

        /** Opens turn-by-turn on the car screen in the driver's own navigation app (Google Maps). */
        fun navIntent(p: LatLon, name: String): Intent =
            Intent(androidx.car.app.CarContext.ACTION_NAVIGATE, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(name)})"))

        fun show(c: Context, a: Alert) {
            channels(c)
            val open = CarPendingIntent.getCarApp(
                c, a.id, Intent(Intent.ACTION_VIEW).setComponent(android.content.ComponentName(c, TripCarAppService::class.java)),
                PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val car = CarAppExtender.Builder()
                .setContentTitle(a.title)
                .setContentText(a.text)
                .setContentIntent(open)
                .setImportance(NotificationManagerCompat.IMPORTANCE_HIGH)
                .setChannelId(ALERTS)
                .build()
            val n = NotificationCompat.Builder(c, ALERTS)
                .setSmallIcon(a.icon)
                .setContentTitle(a.title)
                .setContentText(a.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(a.text))
                .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .setTimeoutAfter(20 * 60_000L)
                .extend(car)
            if (NotificationManagerCompat.from(c).areNotificationsEnabled()) {
                @Suppress("MissingPermission")
                NotificationManagerCompat.from(c).notify(100 + a.id, n.build())
            }
        }
    }
}

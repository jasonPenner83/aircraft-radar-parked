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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarPendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.jason.roadtrip.car.TripCarAppService
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Turns

/**
 * Follows the drive while another app has the screen, speaks the directions, and raises the fuel, break and weather
 * reminders. They pop up over whatever Android Auto is showing.
 */
class DriveService : Service() {
    private var voice: Voice? = null
    private var shown = ""
    private var shownAt = 0L
    private val update = {
        if (!TripEngine.driving) stopSelf() else if (System.currentTimeMillis() - shownAt > 10_000) {
            val (title, text) = words()
            if (title + text != shown) {
                shown = title + text
                shownAt = System.currentTimeMillis()
                getSystemService(NotificationManager::class.java).notify(9, ongoing(title, text))
            }
        }
    }

    /** The next turn while giving directions, otherwise the arrival. */
    private fun words(): Pair<String, String> {
        val e = TripEngine
        val t = e.trip
        val p = e.plan
        val arrive = if (t != null && p != null) "Arrive ${e.timeAt(e.etaOf(t.route.totalKm, p.arrival), t.route.totalKm)}" else "Fuel, break and weather reminders are on"
        val n = (if (e.guiding) e.nextTurn() else null) ?: return "Road Trip is following your drive" to arrive
        val sec = e.untilTurn(n.km)
        return n.text to "In ${Turns.distance(n.km - e.kmNow)}, ${e.away(sec)}, at ${e.timeAt(e.now() + sec.toLong(), n.km)}. $arrive."
    }

    private fun ongoing(title: String, text: String): Notification = Notification.Builder(this, QUIET)
        .setSmallIcon(R.drawable.ic_nav)
        .setContentTitle(title)
        .setContentText(text)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .setCategory(Notification.CATEGORY_NAVIGATION)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TripEngine.init(this)
        channels(this)
        val n = words().let { ongoing(it.first, it.second) }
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
            voice = Voice(this).also { v -> TripEngine.onSay = { v.say(it) } }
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
            TripEngine.onSay = null
            // Let the last words out before the voice goes.
            voice?.let { v -> Handler(Looper.getMainLooper()).postDelayed({ v.close() }, 6000) }
            voice = null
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
            fun answer(action: String) = PendingIntent.getBroadcast(c, 0, Intent(c, RestReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)
            if (a.ask) car.addAction(R.drawable.ic_cup, "Rest soon", answer(RestReceiver.SOON)).addAction(R.drawable.ic_nav, "I'm good", answer(RestReceiver.GOOD))
            val n = NotificationCompat.Builder(c, ALERTS)
                .setSmallIcon(a.icon)
                .setContentTitle(a.title)
                .setContentText(a.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(a.text))
                .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .setTimeoutAfter(20 * 60_000L)
                .apply { if (a.ask) addAction(R.drawable.ic_cup, "Rest soon", answer(RestReceiver.SOON)).addAction(R.drawable.ic_nav, "I'm good", answer(RestReceiver.GOOD)) }
                .extend(car.build())
            if (NotificationManagerCompat.from(c).areNotificationsEnabled()) {
                @Suppress("MissingPermission")
                NotificationManagerCompat.from(c).notify(100 + a.id, n.build())
            }
        }
    }
}

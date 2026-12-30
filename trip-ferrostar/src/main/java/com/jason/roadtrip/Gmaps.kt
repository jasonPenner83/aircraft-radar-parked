package com.jason.roadtrip

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Way
import com.jason.roadtrip.core.Ways
import com.jason.roadtrip.net.Router
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Google Maps does the navigating, and Road Trip follows it: Maps' next turn on screen, Maps' time for
 * the road, and Road Trip's own route line moved to the way Maps is going. All of it comes from the
 * notification Maps keeps up during a drive, because Maps shares nothing else. That notification isn't
 * a documented format, so whatever can't be read is left out rather than guessed.
 */
object Gmaps {
    const val PACKAGE = "com.google.android.apps.maps"
    private const val TAG = "Gmaps"

    /** What Maps said last. [leftKm] and [leftSec] are to wherever Maps is heading, which may be the next stop. */
    class Read(val turn: String, val more: String, val turnIn: String, val leftKm: Double?, val leftSec: Double?, val at: Long, val arrow: Bitmap? = null)

    var on = false; private set
    var read: Read? = null; private set
    /** Every piece of text in the last notification, for working out why something wasn't understood. */
    var raw: List<String> = emptyList(); private set
    /** Maps is navigating right now, and this trip follows it. */
    val live get() = on && read != null && TripEngine.driving
    /** Something the driver should know about how well the two agree. */
    var note: String? = null; private set

    private var prefs: android.content.SharedPreferences? = null
    private val net = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    internal var ways: (LatLon, LatLon) -> List<Route> = Router::ways

    fun init(c: Context) {
        prefs = c.getSharedPreferences("gmaps", Context.MODE_PRIVATE)
        on = prefs!!.getBoolean("on", false)
        // Maps knows the traffic, so its times win over the pace.
        TripEngine.trustPlan = { live }
    }

    fun use(maps: Boolean) {
        on = maps
        prefs?.edit()?.putBoolean("on", maps)?.apply()
        forget()
        TripEngine.refresh()
    }

    private fun forget() {
        note = null
        factor = 1.0
        factorFor = null
        apartSince = 0
        lookedAt = 0
    }

    fun allowed(c: Context) = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")
        ?.split(":")?.any { ComponentName.unflattenFromString(it)?.packageName == c.packageName } ?: false

    /** Android's own page for letting this app read notifications. */
    fun askIntent(c: Context) = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(c, GmapsListener::class.java).flattenToString())

    // ---- reading ----

    private const val NUM = "(\\d+(?:[.,]\\d+)?)"
    private val DIST = Regex("(?<![\\d.,])$NUM\\s*(km|mi|m|ft)\\b", RegexOption.IGNORE_CASE)
    private val TIME = Regex("(?<![\\d.,:])(?:(\\d+)\\s*(?:days?|d)\\b)?[\\s,]*(?:(\\d+)\\s*(?:hours?|hrs?|h)\\b)?[\\s,]*(?:(\\d+)\\s*(?:minutes?|mins?|min)\\b)?", RegexOption.IGNORE_CASE)

    internal fun km(s: String): Double? {
        val m = DIST.find(s) ?: return null
        // "1,309 km" is over a thousand; "5,2 km" is not.
        val n = m.groupValues[1].let { if (Regex("\\d+,\\d{3}").matches(it)) it.replace(",", "") else it.replace(',', '.') }.toDoubleOrNull() ?: return null
        return when (m.groupValues[2].lowercase()) { "km" -> n; "mi" -> n * 1.609344; "ft" -> n * .0003048; else -> n / 1000 }
    }

    internal fun seconds(s: String): Double? = TIME.findAll(s).firstOrNull { m -> (1..3).any { m.groupValues[it].isNotEmpty() } }?.let { m ->
        fun n(i: Int) = m.groupValues[i].toDoubleOrNull() ?: 0.0
        n(1) * 86400 + n(2) * 3600 + n(3) * 60
    }

    /** [texts] in the order Maps shows them, title first. Null when it isn't about a drive under way. */
    internal fun parse(texts: List<String>, at: Long, arrow: Bitmap? = null): Read? {
        val all = texts.map { it.replace('\u00a0', ' ').replace('\u202f', ' ').trim() }.filter { it.isNotEmpty() }.distinct()
        // The summary, such as "2 hr 14 min · 214 km · 3:07 p.m. ETA": one text with a time and a distance.
        val sum = all.firstOrNull { seconds(it) != null && km(it) != null }
        val time = sum ?: all.firstOrNull { seconds(it) != null }
        val rest = all.filter { it != sum && it != time && !it.equals("Google Maps", true) && !it.contains("ETA") }
        val alone = rest.firstOrNull { DIST.matchEntire(it) != null }
        val lead = Regex("^(?:In )?($NUM\\s*(?:km|mi|m|ft))\\b\\s*[-–—·:,]?\\s*(.+)$", RegexOption.IGNORE_CASE)
        val words = rest.filter { it != alone }
        val first = words.firstOrNull()
        val split = first?.let { lead.matchEntire(it) }
        val turn = split?.groupValues?.get(3) ?: first ?: ""
        if (sum == null && time == null && alone == null && split == null) return null
        return Read(turn, words.getOrNull(1) ?: "", alone ?: split?.groupValues?.get(1) ?: "", sum?.let { km(it) }, time?.let { seconds(it) }, at, arrow)
    }

    internal fun texts(n: Notification): List<String> {
        val x = n.extras
        val out = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TITLE_BIG, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_SUB_TEXT, Notification.EXTRA_INFO_TEXT, Notification.EXTRA_SUMMARY_TEXT, "android.shortCriticalText")
            .mapNotNullTo(ArrayList()) { x.getCharSequence(it)?.toString() }
        x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { out += it.toString() }
        return out.flatMap { it.lines() }
    }

    /** Reads the notification's own layout, where Maps has put its directions in some versions. */
    private fun views(c: Context, n: Notification, seen: MutableList<String>): Drawable? {
        var picture: Drawable? = null
        fun walk(v: View) {
            if (v.visibility != View.VISIBLE) return
            if (v is TextView && v !is android.widget.Button) seen += v.text.toString().lines()
            if (v is ImageView && picture == null) picture = v.drawable
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        @Suppress("DEPRECATION")
        for (r: RemoteViews in listOfNotNull(n.bigContentView, n.contentView)) runCatching {
            walk(r.apply(c.createPackageContext(PACKAGE, Context.CONTEXT_RESTRICTED), FrameLayout(c)))
        }.onFailure { Log.w(TAG, "layout: ${it.message}") }
        return picture
    }

    internal fun posted(c: Context, n: Notification) {
        val l = texts(n).toMutableList()
        val inside = views(c, n, l)
        val icon: Icon? = n.getLargeIcon()
        val arrow = runCatching { bitmap(icon?.loadDrawable(c) ?: inside) }.getOrNull()
        val got = parse(l, TripEngine.now(), arrow)
        raw = l.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        // Maps also posts about traffic near home, parking and the like.
        val moving = n.category == Notification.CATEGORY_NAVIGATION || n.flags and Notification.FLAG_ONGOING_EVENT != 0
        if (got == null || !moving) return
        read = got
        if (live) agree(got)
        TripEngine.refresh()
    }

    internal fun gone() {
        if (read == null) return
        read = null
        note = null
        apartSince = 0
        TripEngine.refresh()
    }

    private fun bitmap(d: Drawable?): Bitmap? {
        if (d == null) return null
        val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 96, 96)
        d.draw(Canvas(b))
        return b
    }

    // ---- agreeing with Maps ----

    private var factor = 1.0
    private var factorFor: Route? = null
    private var factorAt = 0L
    private var apartSince = 0L
    private var lookedAt = 0L

    /**
     * The route with Maps' idea of how long it takes, traffic included. Maps' figure for the stretch it's
     * navigating is applied to the rest as well.
     */
    fun timed(r: Route): Route {
        if (!live || factorFor !== r || factor == 1.0 || TripEngine.now() - factorAt > 900) return r
        return Route(r.pts, r.cumKm, DoubleArray(r.cumSec.size) { r.cumSec[it] * factor }).also { r.limit.copyInto(it.limit); it.turns = r.turns }
    }

    /** Everything Maps could be heading for: each stop ahead, then the destination. */
    private fun targets(t: Trip, km: Double): List<Double> =
        (t.vias.filter { it.stop }.map { it.km } + (TripEngine.plan?.stops?.map { it.km } ?: emptyList()) + t.route.totalKm).filter { it > km }.distinct().sorted()

    /** Compares Maps' distance left with ours. If they keep disagreeing, Maps is on another road. */
    private fun agree(g: Read) {
        val t = TripEngine.trip ?: return
        val left = g.leftKm ?: return
        val km = TripEngine.kmNow
        val to = targets(t, km).minByOrNull { abs(it - km - left) } ?: return
        // Maps rounds to whole kilometres, and measures curves a little differently.
        if (abs(to - km - left) <= maxOf(1.5, left * .025)) {
            apartSince = 0
            note = null
            val sec = g.leftSec
            val usual = t.route.secAt(to) - t.route.secAt(km)
            if (sec != null && left > 5 && usual > 0) {
                factor = (sec / usual).coerceIn(.7, 2.5)
                factorFor = t.route
                factorAt = g.at
            }
            return
        }
        if (apartSince == 0L) apartSince = g.at
        // A minute or two covers Maps and Road Trip each working out the same detour.
        if (g.at - apartSince < 90 || TripEngine.busy != null) return
        note = "Google Maps is taking another way"
        if (lookedAt != 0L && g.at - lookedAt < 600) return
        val at = TripEngine.here ?: return
        lookedAt = g.at
        val next = t.vias.firstOrNull { it.stop && it.km > km + 2 }
        val end = next?.let { LatLon(it.lat, it.lon) } ?: LatLon(t.dest.lat, t.dest.lon)
        val find = ways
        net.execute {
            val way = runCatching { pick(Ways.sort(find(at, end)), left) }.onFailure { Log.w(TAG, "other ways: ${it.message}") }.getOrNull() ?: return@execute
            main.post {
                if (live && TripEngine.trip?.route === t.route) {
                    apartSince = 0
                    TripEngine.goBy(way.through)
                }
            }
        }
    }

    /** The way as long as Maps says it is. Null when none is, or when two are and it could be either. */
    internal fun pick(l: List<Way>, left: Double): Way? = l.filter { abs(it.route.totalKm - left) <= maxOf(1.5, left * .015) }.singleOrNull()

    // ---- on screen ----

    /** Maps' next turn, in place of Road Trip's. */
    fun draw(c: Canvas, box: RectF, dp: Float, p: Paint) {
        val g = read ?: return
        p.style = Paint.Style.FILL
        p.color = 0xF0173A57.toInt()
        c.drawRoundRect(box, 12 * dp, 12 * dp, p)
        var x = box.left + 12 * dp
        g.arrow?.let {
            val s = box.height() * .7f
            c.drawBitmap(it, null, RectF(x, box.centerY() - s / 2, x + s, box.centerY() + s / 2), p)
            x += s + 12 * dp
        }
        fun words(s: String, size: Float, color: Int, y: Float) {
            p.textSize = size * dp
            p.color = color
            p.textAlign = Paint.Align.LEFT
            val room = box.right - 10 * dp - x
            val n = p.breakText(s, true, room, null)
            c.drawText(if (n < s.length) s.take(maxOf(0, n - 1)) + "…" else s, x, y, p)
        }
        p.isFakeBoldText = true
        val top = listOf(g.turnIn, g.turn).filter { it.isNotEmpty() }.joinToString("  ")
        words(top.ifEmpty { "Google Maps is navigating" }, 20f, 0xFFFFFFFF.toInt(), box.top + box.height() * .45f)
        p.isFakeBoldText = false
        words(g.more.ifEmpty { "Google Maps" }, 15f, 0xFFD5E2EC.toInt(), box.top + box.height() * .82f)
    }

    /** For the phone: what came in, word for word, and what was made of it. */
    fun report(c: Context): String {
        if (!allowed(c)) return "This app can't read Google Maps' notification yet. Allow it in Android's settings first."
        val g = read
        val got = if (g == null) "Google Maps isn't navigating, or its notification wasn't understood." else listOf(
            "Next turn: ${g.turn.ifEmpty { "not found" }}", "In: ${g.turnIn.ifEmpty { "not found" }}",
            "Distance left: ${g.leftKm?.let { "%.1f km".format(java.util.Locale.US, it) } ?: "not found"}",
            "Time left: ${g.leftSec?.let { TripEngine.hm(it) } ?: "not found"}", "Arrow: ${if (g.arrow != null) "yes" else "not found"}").joinToString("\n")
        return got + (if (raw.isEmpty()) "" else "\n\nWord for word:\n" + raw.joinToString("\n"))
    }
}

/** Android hands this every ongoing notification once the driver allows it. Only Google Maps' are looked at. */
class GmapsListener : NotificationListenerService() {
    override fun onListenerConnected() {
        TripEngine.init(this)
        runCatching { activeNotifications }.getOrNull()?.forEach { onNotificationPosted(it) }
    }

    override fun onNotificationPosted(s: StatusBarNotification) {
        if (s.packageName != Gmaps.PACKAGE) return
        TripEngine.init(this)
        runCatching { Gmaps.posted(this, s.notification) }.onFailure { Log.w("Gmaps", "couldn't read it", it) }
        if (Gmaps.read != null) key = s.key
    }

    override fun onNotificationRemoved(s: StatusBarNotification) {
        if (s.packageName == Gmaps.PACKAGE && s.key == key) Gmaps.gone()
    }

    override fun onListenerDisconnected() = Gmaps.gone()

    private var key: String? = null
}

package com.jason.roadtrip

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.GestureDetector
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.core.Sky
import com.jason.roadtrip.core.Stop
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.core.Wx
import com.jason.roadtrip.net.MapsShare
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.net.Search
import com.jason.roadtrip.render.Icons
import com.jason.roadtrip.render.Ink
import com.jason.roadtrip.render.TileStore
import com.jason.roadtrip.render.TripRenderer
import java.util.Calendar
import java.util.concurrent.Executors
import kotlin.math.ln

/** Phone screen: plan the trip, look it over, start the drive. */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var map: TripMapView
    private lateinit var search: EditText
    private lateinit var results: LinearLayout
    private lateinit var body: LinearLayout
    private var shown = false
    private var lastKey = ""
    /** Set while the search box is picking a stop instead of a destination. */
    private var addingStop = false
    private var pickedKind: StopKind? = null
    /** Where the last shared directions began, when that isn't where the phone is. Offered, never assumed. */
    private var otherStart: MapsShare.Point? = null
    private val changed: () -> Unit = { refresh() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        TripEngine.init(this)
        window.decorView.setBackgroundColor(Ink.BG)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        search = EditText(this).apply {
            hint = "Where to?"
            setHintTextColor(Ink.DIM)
            setTextColor(Ink.TEXT)
            textSize = 17f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = box(0xFF1B2835.toInt(), 12)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setOnEditorActionListener { _, _, _ -> find(text.toString()); true }
        }
        bar.addView(search, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(button("Settings", false) { settingsDialog() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(8) })
        root.addView(bar)

        results = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(4))
        }
        root.addView(results)
        map = TripMapView(this)
        root.addView(map, LinearLayout.LayoutParams(MATCH_PARENT, 0, 4f))
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 6f))
        root.setOnApplyWindowInsetsListener { v, i ->
            val s = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(s.left, s.top, s.right, s.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(root)

        val want = arrayOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
            android.Manifest.permission.POST_NOTIFICATIONS,
            "com.google.android.gms.permission.CAR_FUEL",
        ).filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (want.isNotEmpty()) requestPermissions(want.toTypedArray(), 1)
        if (state == null) shared(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared(intent)
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        TripEngine.restartGps()
        refresh()
    }

    override fun onStart() {
        super.onStart()
        shown = true
        TripEngine.listen(changed)
        TripEngine.acquireGps()
        if (TripEngine.driving && !DriveService.running) DriveService.start(this)
        lastKey = ""
        refresh()
    }

    override fun onStop() {
        shown = false
        TripEngine.unlisten(changed)
        TripEngine.releaseGps()
        super.onStop()
    }

    override fun onDestroy() {
        map.close()
        io.shutdown()
        super.onDestroy()
    }

    // ---- finding a place ----

    private fun shared(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        toast("Reading what you shared")
        io.execute {
            try {
                val r = MapsShare.read(text)
                // Opened by the share itself, the app may still be waiting for the phone's location.
                var tries = 0
                while (TripEngine.here == null && tries++ < 32) Thread.sleep(250)
                val here = TripEngine.here
                val route = r?.route?.let { MapsShare.locate(it, here) }
                main.post {
                    if (route != null) follow(route)
                    else if (r?.place != null) choose(r.place)
                    else if (r?.query != null) {
                        search.setText(r.query)
                        find(r.query)
                    } else toast("Couldn't read that link. Type the place's name instead.")
                }
            } catch (e: Exception) {
                // Stays on screen: the trip still showing is the old one.
                main.post {
                    clearSearch()
                    results.addView(label("${e.message ?: "Couldn't read that link."} The route you shared wasn't loaded.", 15f, Ink.AMBER))
                }
            }
        }
    }

    /**
     * Plans along directions shared from Google Maps: same stops, same route points. The trip begins at
     * the phone whatever the link says, because the start in a link is often a guess or a bare address.
     */
    internal fun follow(route: List<MapsShare.Point>) {
        val end = route.last()
        val at = end.at ?: return toast("That link has no destination in it")
        val start = route.first()
        val vias = route.subList(1, route.size - 1).mapNotNull { p ->
            p.at?.let { Via(MapsShare.shortName(p.name), it.lat, it.lon, p.stop) }
        }
        val here = TripEngine.here
        clearSearch()
        otherStart = start.takeIf { !TripEngine.driving && it.at != null && here != null && Geo.km(it.at, here) > 25 }
        TripEngine.planTrip(
            Place(MapsShare.shortName(end.name), "From Google Maps", at.lat, at.lon),
            from = if (here == null) start.at else null, vias = vias,
        )
    }

    private fun find(q: String) {
        if (q.isBlank()) return
        hideKeyboard()
        results.removeAllViews()
        results.addView(label("Searching…", 15f, Ink.DIM))
        io.execute {
            val r = runCatching { Search.find(q, TripEngine.here) }
            main.post {
                results.removeAllViews()
                val list = r.getOrDefault(emptyList())
                if (list.isEmpty()) results.addView(label(if (r.isSuccess) "Nothing found. Try adding the city." else "Search isn't answering. Check your connection.", 15f, Ink.DIM))
                for (p in list.take(5)) results.addView(placeRow(p))
            }
        }
    }

    private fun placeRow(p: Place): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = ripple(box(0xFF16212C.toInt(), 10))
        setPadding(dp(14), dp(10), dp(14), dp(10))
        addView(label(p.name, 16f, Ink.TEXT, true))
        if (p.detail.isNotEmpty()) addView(label(p.detail, 13f, Ink.DIM))
        setOnClickListener { choose(p) }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) }
    }

    private fun clearSearch() {
        otherStart = null
        hideKeyboard()
        addingStop = false
        search.hint = "Where to?"
        search.setText("")
        search.clearFocus()
        results.removeAllViews()
        map.free = false
    }

    private fun choose(p: Place) {
        if (addingStop && TripEngine.trip != null) {
            clearSearch()
            val kind = pickedKind
            if (kind != null) TripEngine.addStop(p, kind) else kindDialog(p.name) { TripEngine.addStop(p, it) }
            return
        }
        clearSearch()
        TripEngine.planTrip(p)
    }

    // ---- trip ----

    private fun refresh() {
        if (!shown) return
        map.invalidate()
        val e = TripEngine
        // Directions are no use on a screen that went dark.
        if (e.guiding) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Rebuild the list only when something in it changed, not on every GPS fix.
        val key = "${e.busy}|${e.error}|${e.driving}|${e.trip?.hashCode()}|${e.trip?.report?.at}|${e.plan?.hashCode()}|${e.wxNow}|${e.fuelPct()?.toInt()}|${e.truckAt}|${e.recents.size}|${e.startGapKm() > 5}|${e.guide}|${e.held}"
        if (key == lastKey) return
        lastKey = key
        body.removeAllViews()
        e.error?.let { body.addView(label(it, 15f, Ink.RED).pad(0, 0, 0, 10)) }
        e.busy?.let { body.addView(label("$it…", 15f, Ink.ROUTE).pad(0, 0, 0, 10)) }
        val t = e.trip
        val p = e.plan
        if (t == null || p == null) {
            if (e.busy == null) empty()
            return
        }
        val total = t.route.totalKm - e.kmNow
        body.addView(label(t.dest.name, 24f, Ink.TEXT, true))
        body.addView(label("Arrive ${e.time(p.arrival, t.offsetAt(t.route.totalKm))}", 18f, Ink.TEXT).pad(0, 2, 0, 0))
        val nights = p.stops.filter { it.night }
        val road = (p.arrival - p.startEpoch - nights.sumOf { it.minutes * 60L }).toDouble()
        val sleep = if (nights.isEmpty()) "" else " and ${if (nights.size == 1) "a night" else "${nights.size} nights"} on the way"
        body.addView(label("${total.toInt()} km, ${e.hm(road)} with ${e.hm(p.stopMinutes * 60.0)} of stops$sleep. " +
            "About ${p.fuelUsedL.toInt()} L (${e.money(p.fuelUsedL * e.settings.price)}). Traffic isn't included.", 14f, Ink.DIM).pad(0, 4, 0, 12))

        val gap = e.startGapKm()
        if (gap > 5 && e.busy == null) {
            body.addView(note("This trip starts ${gap.toInt()} km from where you are.", Ink.AMBER))
            body.addView(button("Start from my location", false) { e.startHere() },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        } else otherStart?.takeIf { !e.driving && e.busy == null }?.let { s ->
            val name = if (s.name == "Your location") "the link's start" else MapsShare.shortName(s.name)
            body.addView(note("This trip starts where you are. The Google Maps link started somewhere else.", Ink.DIM))
            body.addView(button("Start from $name instead", false) {
                otherStart = null
                e.planTrip(t.dest, t.departEpoch, s.at, t.vias, t.arriveBy)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        }
        // Sleeping "in Saskatoon" still needs an actual bed.
        t.vias.filter { it.night && it.km > e.kmNow && t.towns.any { x -> x.name == it.name } }.forEach { v ->
            body.addView(button("Suggest a hotel in ${v.name}", false) { nearDialog(StopKind.NIGHT, v.km, v.name, LatLon(v.lat, v.lon)) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        }
        viaText(t.vias)?.let { body.addView(label(it, 14f, Ink.TEXT).pad(0, 0, 0, 12)) }
        body.addView(row(
            if (e.driving) button("End drive", true) { e.endDrive() }
            else button("Start drive", true) { e.startDrive(); DriveService.start(this) },
            button("Open in Google Maps", false) { openMaps() },
        ))
        body.addView(row(
            button(if (e.driving) "Filled up" else "Leave: ${depart()}", false) { if (e.driving) e.filledUp() else departDialog() },
            button("Fuel ${e.fuelPct()?.toInt() ?: 100}%", false) { fuelDialog() },
        ).pad(0, 8, 0, 0))
        body.addView(row(
            button(if (e.wxNow) "Weather: right now" else "Weather: as you drive", false) { e.toggleWx() },
            button("Clear trip", false) { e.clearTrip() },
        ).pad(0, 8, 0, 0))
        body.addView(row(
            button("Add a stop", false) { addDialog() },
            button(if (t.arriveBy > 0) "By ${e.time(t.arriveBy, t.offsetAt(t.route.totalKm))}" else "Arrive by…", false) { arriveDialog() },
        ).pad(0, 8, 0, 0))
        body.addView(row(
            button("Directions: ${if (e.held) "paused" else e.guide.label}", false) { guideDialog() },
            button("Share my ETA", false) { shareEta() },
        ).pad(0, 8, 0, 14))
        fuelText()?.let { body.addView(label(it, 13f, Ink.DIM).pad(0, 0, 0, 12)) }
        Ahead.spareText(p)?.let { spare ->
            val leave = p.leaveBy?.takeIf { !e.driving && it > e.now() }
                ?.let { " Leave by ${e.time(it, t.offsetAt(e.kmNow))} to keep half an hour in hand." } ?: ""
            body.addView(note("$spare.$leave", if ((p.spare ?: 0) < 0) Ink.RED else Ink.GREEN))
        }

        if (e.gainedSec > 30) body.addView(note("Driving over the limit has gained ${e.hm(e.gainedSec)} so far and burned " +
            "${e.money(e.burnedL * e.settings.price)} of extra fuel.", Ink.AMBER))
        for (w in p.warnings) body.addView(note(w, Ink.AMBER))
        for (g in t.gaps) body.addView(note(g, Ink.DIM))
        roadsText()?.let { body.addView(note(it, if (t.report?.roads?.any { r -> r.closed && r.to > e.kmNow } == true) Ink.RED else Ink.DIM)) }
        for (i in Ahead.forPhone(e)) body.addView(item(i))
        val skipped = t.skips.count { it.km > e.kmNow }
        if (skipped > 0) body.addView(button("Put back ${if (skipped == 1) "the skipped stop" else "$skipped skipped stops"}", false) { e.unskip() },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        body.addView(label("Weather: Open-Meteo.com. Road reports: Manitoba 511, Saskatchewan Highway Hotline, Alberta 511, Ontario 511, through Esri Canada. Map, stations and speed limits: © OpenStreetMap contributors. Routes: Valhalla and OSRM by FOSSGIS. " +
            "Stations and limits can be out of date; signs win.", 12f, Ink.DIM).pad(0, 14, 0, 0))
    }

    /** What the provinces report about the roads, in a line or two. */
    private fun roadsText(): String? {
        val e = TripEngine
        val t = e.trip ?: return null
        val r = t.report ?: return if (e.busy == null && com.jason.roadtrip.net.Roads.along(t.route).isNotEmpty()) "Road reports didn't load. Check 511 before you leave." else null
        val shut = r.roads.count { it.closed && it.to > e.kmNow }
        return listOfNotNull(
            if (shut > 0) "${if (shut == 1) "A closure is" else "$shut closures are"} reported on your route. Check 511 for the detour; this route doesn't avoid it." else null,
            "Roads at ${e.time(r.at, t.offsetAt(e.kmNow))}: ${r.summary(e.kmNow, t.route.totalKm)}.",
            if (r.missing.isEmpty()) null else "No current report from ${r.missing.joinToString(" or ")}, so check 511 there." + if ("Saskatchewan" in r.missing && e.saskKey.isEmpty()) " A free key in Settings adds Saskatchewan." else "",
            if (e.later()) "Check again before you leave." else null,
        ).joinToString(" ")
    }

    /** Where the fuel level comes from, so a surprising number can be judged. */
    private fun fuelText(): String? {
        val e = TripEngine
        return if (e.later()) "Assumes ${e.fuelPct()?.toInt()}% in the tank when you leave. Tap Fuel to change that."
        else if (e.truckAt > 0) "The truck reported its fuel at ${e.time(e.truckAt, java.util.TimeZone.getDefault().getOffset(e.truckAt * 1000) / 1000)}. Driving since then is estimated."
        else null
    }

    private fun empty() {
        body.addView(label("Plan a trip", 22f, Ink.TEXT, true))
        body.addView(label("Search for a place above, or plan the route in Google Maps, tap Share and pick Plan road trip.", 15f, Ink.DIM).pad(0, 4, 0, 14))
        for (r in TripEngine.recents) body.addView(placeRow(r))
        val b = button("Check for an app update", false) { update() }
        body.addView(b, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
    }

    private fun item(i: Ahead.Item): View = LinearLayout(this).apply {
        gravity = Gravity.TOP
        setPadding(0, dp(10), 0, dp(10))
        addView(ItemIcon(context, i), LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(i.title, 16f, Ink.TEXT, i.kind != Ahead.Kind.WEATHER))
            val risk = i.wx?.risk ?: Risk.OK
            addView(label(i.detail, 14f, if (i.kind == Ahead.Kind.WEATHER && risk != Risk.OK) Ink.risk(risk) else Ink.DIM))
            // A stop in bad weather is worth a line of its own.
            if ((i.kind == Ahead.Kind.FUEL || i.kind == Ahead.Kind.BREAK || i.kind == Ahead.Kind.STOP) && i.wx != null)
                addView(label("${i.wx.temp}, ${i.wx.label}", 14f, if (risk == Risk.OK) Ink.DIM else Ink.risk(risk)))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (i.nav != null) {
            background = ripple(null)
            val go = { open("https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=${i.nav.lat},${i.nav.lon}") }
            val own = i.kind == Ahead.Kind.STOP || i.kind == Ahead.Kind.NIGHT
            setOnClickListener { if (own) stopDialog(i, go) else if (i.stop != null) skipDialog(i, i.stop, go) else go() }
        }
    }

    private class ItemIcon(c: Context, private val i: Ahead.Item) : View(c) {
        override fun onDraw(c: Canvas) {
            val s = width.toFloat()
            when (i.kind) {
                Ahead.Kind.FUEL -> Icons.pump(c, s / 2, s / 2, s * .7f, Ink.TEXT, Ink.BG)
                Ahead.Kind.BREAK -> Icons.cup(c, s / 2, s / 2, s * .7f, Ink.TEXT)
                Ahead.Kind.STOP, Ahead.Kind.NIGHT -> Icons.own(c, i.own ?: StopKind.PASS, s / 2, s / 2, s * .7f, Ink.TEXT, Ink.BG)
                Ahead.Kind.ROAD -> Icons.warn(c, s / 2, s / 2, s * .7f, Ink.risk(i.road?.risk), Ink.BG)
                Ahead.Kind.ARRIVE -> Icons.flag(c, s / 2, s / 2, s * .7f, Ink.GREEN)
                else -> Icons.sky(c, i.wx?.sky ?: Sky.CLOUDY, i.wx?.day ?: true, s / 2, s / 2, s * .9f)
            }
        }
    }

    /** Hands the trip to Google Maps with our stops in it, so both apps follow the same road. */
    private fun openMaps() {
        val t = TripEngine.trip ?: return
        val km = TripEngine.kmNow
        val own = t.vias.filter { it.km > km }.map { it.km to LatLon(it.lat, it.lon) }
        val planned = TripEngine.plan?.stops?.filter { it.km > km && it.real && it.own == null }?.map { it.km to LatLon(it.lat, it.lon) } ?: emptyList()
        open(mapsUrl(t.dest, waypoints(own, planned)))
    }

    private fun open(url: String) {
        // Google Maps gives the directions from here, so two voices don't talk over each other.
        if (TripEngine.driving) TripEngine.holdGuide()
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        runCatching { startActivity(Intent(i).setPackage("com.google.android.apps.maps")) }
            .recoverCatching { startActivity(i) }
            .onFailure { toast("Google Maps isn't installed") }
    }

    // ---- dialogs ----

    private fun depart(): String {
        val t = TripEngine.trip ?: return "now"
        return if (t.departEpoch <= TripEngine.now() + 60) "now" else TripEngine.time(t.departEpoch, java.util.TimeZone.getDefault().getOffset(t.departEpoch * 1000) / 1000)
    }

    private fun departDialog() {
        AlertDialog.Builder(this).setTitle("When are you leaving?")
            .setItems(arrayOf("Now", "Pick a day and time")) { _, w ->
                if (w == 0) TripEngine.setDepart(0) else {
                    val c = Calendar.getInstance()
                    DatePickerDialog(this, { _, y, m, d ->
                        TimePickerDialog(this, { _, h, min ->
                            c.set(y, m, d, h, min, 0)
                            TripEngine.setDepart(c.timeInMillis / 1000)
                        }, 8, 0, false).show()
                    }, c[Calendar.YEAR], c[Calendar.MONTH], c[Calendar.DAY_OF_MONTH]).apply {
                        datePicker.minDate = System.currentTimeMillis() - 1000
                        datePicker.maxDate = System.currentTimeMillis() + 14 * 86_400_000L
                    }.show()
                }
            }.show()
    }

    private fun kindDialog(title: String, f: (StopKind) -> Unit) {
        val s = TripEngine.settings
        val names = StopKind.entries.map { if (s.minutes(it) > 0) "${it.label} (${s.minutes(it)} min)" else it.label }
        AlertDialog.Builder(this).setTitle(title).setItems(names.toTypedArray()) { _, w -> f(StopKind.entries[w]) }.show()
    }

    private fun addDialog() {
        val kinds = listOf(StopKind.FAST_FOOD, StopKind.RESTAURANT, StopKind.FUEL, StopKind.BREAK, StopKind.NIGHT)
        AlertDialog.Builder(this).setTitle("What kind of stop?")
            .setItems(arrayOf("Fast food", "Restaurant", "Gas", "Break", "Overnight (suggests hotels)", "A place I know")) { _, w ->
                if (w == kinds.size) startAddingStop(null) else spotDialog(kinds[w])
            }.show()
    }

    /** Which town, by the time you'd be there. */
    private fun spotDialog(kind: StopKind) {
        val l = Ahead.spots(TripEngine, kind, 12)
        AlertDialog.Builder(this).setTitle("${kind.label}: where?")
            .setItems((l.map { "${it.name}\n${it.detail}" } + "Search for a place").toTypedArray()) { _, w ->
                if (w == l.size) startAddingStop(kind) else nearDialog(kind, l[w].km, l[w].name)
            }.show()
    }

    /** Places around a spot, quickest first. [replace] is the stop to move there, or null to add one. */
    private fun nearDialog(kind: StopKind, km: Double, name: String, replace: LatLon? = null) {
        val r = TripEngine.trip?.route ?: return
        toast("Looking around $name")
        io.execute {
            val f = runCatching { Search.near(r, km, kind, TripEngine.trip?.pois ?: emptyList()) }
            main.post {
                if (isFinishing || isDestroyed) return@post
                val l = f.getOrDefault(emptyList())
                if (l.isEmpty()) return@post toast(if (f.isSuccess) "Nothing mapped around $name. Try another town, or search by name." else "Search isn't answering. Check your connection.")
                AlertDialog.Builder(this).setTitle("${kind.label} around $name")
                    .setItems(l.map { "${it.place.name}\n${it.offText()}" }.toTypedArray()) { _, w ->
                        val p = l[w].place
                        if (kind == StopKind.NIGHT) hotelDialog(p) { TripEngine.moveStop(replace, p, kind) } else TripEngine.moveStop(replace, p, kind)
                    }.show()
            }
        }
    }

    /** The open map has no ratings or prices, so offer a look at Google Maps before settling on one. */
    private fun hotelDialog(p: Place, pick: () -> Unit) {
        AlertDialog.Builder(this).setTitle(p.name)
            .setItems(arrayOf("Sleep here", "See reviews and prices in Google Maps")) { _, w ->
                if (w == 0) pick() else {
                    open("https://www.google.com/maps/search/?api=1&query=" + Uri.encode("${p.name}, ${p.detail}"))
                    hotelDialog(p, pick)
                }
            }.show()
    }

    private fun startAddingStop(kind: StopKind?) {
        addingStop = true
        pickedKind = kind
        search.hint = "Where do you want to stop?"
        search.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(search, 0)
    }

    private fun guideDialog() {
        AlertDialog.Builder(this).setTitle("Turn-by-turn directions")
            .setItems(arrayOf("Spoken and on screen", "On screen only", "Off")) { _, w -> TripEngine.setGuide(Guide.entries[w]) }.show()
    }

    /** Opens the share sheet with a message; who it goes to is up to the driver. */
    private fun shareEta() {
        val text = Ahead.shareText(TripEngine) ?: return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share your ETA"))
    }

    private fun stopDialog(i: Ahead.Item, go: () -> Unit) {
        val at = i.nav ?: return
        val kind = i.own ?: StopKind.PASS
        val opts = ArrayList<Pair<String, () -> Unit>>()
        if (kind != StopKind.PASS) opts += (if (kind == StopKind.NIGHT) "Suggest hotels around here" else "Pick another place around here") to { nearDialog(kind, i.km, i.name, at) }
        opts += "Navigate there in Google Maps" to go
        opts += "Change what it's for (${kind.label.lowercase()})" to { kindDialog(i.name) { TripEngine.setKind(at, it) } }
        opts += "Remove this stop" to { TripEngine.removeStop(at) }
        AlertDialog.Builder(this).setTitle(i.name).setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }.show()
    }

    private fun skipDialog(i: Ahead.Item, s: Stop, go: () -> Unit) {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        if (s.real) opts += "Guide me there" to { TripEngine.guideTo(s) }
        opts += "Navigate there in Google Maps" to go
        opts += "Skip this stop\n${Ahead.skipText(s)}" to { TripEngine.skip(s) }
        if (s.fuel) opts += "Another gas station around here" to { nearDialog(StopKind.FUEL, s.km, s.town.ifEmpty { s.name }) }
        if (s.rest) {
            opts += "Fast food around here instead" to { nearDialog(StopKind.FAST_FOOD, s.km, s.town.ifEmpty { s.name }) }
            opts += "Restaurant around here instead" to { nearDialog(StopKind.RESTAURANT, s.km, s.town.ifEmpty { s.name }) }
        }
        AlertDialog.Builder(this).setTitle(i.name).setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }.show()
    }

    /** The time picked is local time at the destination. */
    private fun arriveDialog() {
        val t = TripEngine.trip ?: return
        val zone = java.time.ZoneOffset.ofTotalSeconds(t.offsetAt(t.route.totalKm))
        val at = java.time.Instant.ofEpochSecond(if (t.arriveBy > 0) t.arriveBy else TripEngine.plan?.arrival ?: TripEngine.now()).atOffset(zone)
        AlertDialog.Builder(this).setTitle("Be in ${t.dest.name} by")
            .setItems(arrayOf("Pick a day and time (${t.dest.name} time)", "No set time")) { _, w ->
                if (w == 1) TripEngine.setArriveBy(0) else DatePickerDialog(this, { _, y, m, d ->
                    TimePickerDialog(this, { _, h, min ->
                        TripEngine.setArriveBy(java.time.LocalDateTime.of(y, m + 1, d, h, min).toEpochSecond(zone))
                    }, at.hour, at.minute, false).show()
                }, at.year, at.monthValue - 1, at.dayOfMonth).show()
            }.show()
    }

    private fun fuelDialog() {
        val opts = listOf(100, 88, 75, 63, 50, 38, 25, 13)
        val names = arrayOf("Full", "7/8", "3/4", "5/8", "1/2", "3/8", "1/4", "1/8")
        AlertDialog.Builder(this).setTitle("How much is in the tank?")
            .setItems(names) { _, w -> TripEngine.setFuelPct(opts[w].toDouble()) }.show()
    }

    private fun settingsDialog() {
        val s = TripEngine.settings
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        fun field(name: String, v: String): EditText {
            box.addView(TextView(this).apply { text = name; textSize = 14f; setPadding(0, dp(8), 0, 0) })
            return EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(v)
                box.addView(this)
            }
        }
        fun n(d: Double) = if (d == Math.floor(d)) d.toInt().toString() else d.toString()
        val tank = field("Tank size (L)", n(s.tankL))
        val per = field("Highway fuel use at 100 km/h (L/100 km)", n(s.per100))
        val res = field("Refuel before the tank drops below (%)", n(s.reservePct))
        val price = field("Fuel price ($ per L)", n(s.price))
        val every = field("Take a break every (minutes of driving)", "${s.breakEveryMin}")
        val len = field("Break length (minutes)", "${s.breakMin}")
        val fill = field("Fuel stop length (minutes)", "${s.fuelMin}")
        val fast = field("Fast food stop length (minutes)", "${s.fastMin}")
        val meal = field("Restaurant stop length (minutes)", "${s.mealMin}")
        val sask = field("Saskatchewan road report key (free from hotline.gov.sk.ca)", TripEngine.saskKey)
        sask.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        AlertDialog.Builder(this).setTitle("Truck and breaks").setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                fun EditText.d(def: Double, lo: Double, hi: Double) = (text.toString().toDoubleOrNull() ?: def).coerceIn(lo, hi)
                TripEngine.setSaskKey(sask.text.toString())
                TripEngine.updateSettings(Settings(
                    tank.d(s.tankL, 20.0, 400.0), per.d(s.per100, 4.0, 60.0), res.d(s.reservePct, 0.0, 60.0), price.d(s.price, 0.1, 10.0),
                    every.d(s.breakEveryMin.toDouble(), 20.0, 600.0).toInt(), len.d(s.breakMin.toDouble(), 0.0, 180.0).toInt(),
                    fill.d(s.fuelMin.toDouble(), 0.0, 60.0).toInt(),
                    fast.d(s.fastMin.toDouble(), 0.0, 180.0).toInt(), meal.d(s.mealMin.toDouble(), 0.0, 300.0).toInt(),
                ))
            }.show()
    }

    // ---- updating ----

    private fun update() {
        when (Updater.shizukuState()) {
            Updater.ShizukuState.NOT_RUNNING -> return toast("Start Shizuku first, then try again")
            Updater.ShizukuState.NEEDS_PERMISSION -> {
                rikka.shizuku.Shizuku.requestPermission(Updater.SHIZUKU_REQUEST)
                return toast("Allow Shizuku, then tap again")
            }
            else -> Unit
        }
        toast("Checking for an update")
        io.execute {
            try {
                val r = Updater.latest()
                if (r.versionCode <= Updater.installedVersion(this)) return@execute main.post { toast("You have the latest version") }.let { }
                main.post { toast("Installing version 1.${r.versionCode}") }
                Updater.downloadAndInstall(this, r) { }
            } catch (e: Exception) {
                main.post { toast("Update failed: ${e.message}") }
            }
        }
    }

    // ---- view helpers ----

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun hideKeyboard() =
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(search.windowToken, 0)

    private fun box(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun ripple(d: GradientDrawable?) = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), d, d ?: box(-1, 8))

    private fun label(s: String, size: Float, color: Int, strong: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (strong) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun note(s: String, color: Int): View = label(s, 14f, color).apply {
        background = box(0xFF16212C.toInt(), 10)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) }
    }

    private fun button(s: String, main: Boolean, f: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        textSize = 15f
        stateListAnimator = null
        minHeight = dp(48)
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(if (main) 0xFF06121C.toInt() else Ink.TEXT)
        background = ripple(box(if (main) Ink.ROUTE else 0xFF22313F.toInt(), 12))
        setOnClickListener { f() }
    }

    private fun row(vararg v: View) = LinearLayout(this).apply {
        isBaselineAligned = false
        v.forEachIndexed { i, x ->
            addView(x, LinearLayout.LayoutParams(0, dp(50), 1f).apply { if (i > 0) leftMargin = dp(8) })
        }
    }

    private fun View.pad(l: Int, t: Int, r: Int, b: Int) = apply { setPadding(dp(l), dp(t), dp(r), dp(b)) }

    companion object {
        /** What was carried over from Google Maps, in words. Null for a plain trip. */
        fun viaText(vias: List<Via>): String? {
            if (vias.isEmpty()) return null
            val stops = vias.filter { it.stop }.map { it.name }
            val pts = vias.size - stops.size
            val bits = ArrayList<String>()
            if (stops.isNotEmpty()) bits += stops.joinToString(", ")
            if (pts > 0) bits += if (pts == 1) "1 route point" else "$pts route points"
            return "By way of ${bits.joinToString(" and ")}."
        }

        /** Google Maps takes nine points at most. The driver's own come first, then planned stops. */
        fun waypoints(own: List<Pair<Double, LatLon>>, planned: List<Pair<Double, LatLon>>): List<LatLon> =
            (own + planned).take(9).sortedBy { it.first }.map { it.second }

        /** Google Maps' documented directions link. The starting point is left out, so it uses "your location". */
        fun mapsUrl(dest: Place, stops: List<LatLon>): String {
            val w = if (stops.isEmpty()) "" else "&waypoints=" + Uri.encode(stops.joinToString("|") { "${it.lat},${it.lon}" })
            return "https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=${dest.lat},${dest.lon}$w"
        }
    }
}

/** The route map on the phone: drag, pinch, double-tap to go back to the whole route. */
class TripMapView(c: Context) : View(c) {
    private val tiles = TileStore(c) { invalidate() }
    private val ren = TripRenderer(tiles)
    var free = false
        set(v) {
            field = v
            freeAt = System.currentTimeMillis()
        }
    private var freeAt = 0L
    private var fitFor: Any? = null

    private val scale = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            free = true
            ren.cam.zoom = (ren.cam.zoom + ln(d.scaleFactor.toDouble()) / ln(2.0)).coerceIn(3.0, 16.0)
            invalidate()
            return true
        }
    })
    private val drag = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            free = true
            val k = ren.cam.size(ren.tileSize())
            ren.cam.x += dx / k
            ren.cam.y = (ren.cam.y + dy / k).coerceIn(0.0, 1.0)
            invalidate()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            free = false
            invalidate()
            return true
        }
    })

    init {
        tiles.trim()
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scale.onTouchEvent(e)
        if (!scale.isInProgress) drag.onTouchEvent(e)
        return true
    }

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        ren.dp = d
        val e = TripEngine
        val t = e.trip
        if (t?.route !== fitFor) {
            fitFor = t?.route
            free = false
        }
        val banner = if (e.guiding) 120 * d else 0f
        if (free && e.guiding && System.currentTimeMillis() - freeAt > 20_000) free = false
        if (!free && e.closeUp()) {
            ren.cam.fit(TripRenderer.closeUp(e), RectF(34 * d, banner + 30 * d, width - 34 * d, height - 30 * d), width, height, ren.tileSize(), 16.0)
        } else if (!free) {
            val pts = t?.route?.pts?.let { p -> p.filterIndexed { i, _ -> i % (p.size / 400).coerceAtLeast(1) == 0 } + p.last() }
            if (pts != null) ren.cam.fit(pts, RectF(34 * d, banner + 34 * d, width - 34 * d, height - 30 * d), width, height, ren.tileSize())
            else TripEngine.here?.let { ren.cam.fit(listOf(it), RectF(0f, 0f, width.toFloat(), height.toFloat()), width, height, ren.tileSize(), 9.0) }
        }
        ren.map(c, width, height, RectF(0f, 0f, width.toFloat(), height.toFloat()))
        ren.route(c, width, height, e)
        if (e.guiding) ren.turn(c, RectF(8 * d, 8 * d, width - 8 * d, banner), e)
    }

    fun close() = tiles.close()
}

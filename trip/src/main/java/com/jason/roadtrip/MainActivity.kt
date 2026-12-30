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
import com.jason.roadtrip.core.Zones
import com.jason.roadtrip.render.letter
import com.jason.roadtrip.net.Router
import com.jason.roadtrip.core.Way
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
    private lateinit var scroll: ScrollView
    /** Other ways to drive one leg of the trip, while choosing between them. */
    internal var ways: Ways? = null
    /** Driving time when editing began, to show what the changes cost. */
    private var before = 0.0
    private var backUsed = false
    private var resume = false
    private val back by lazy { android.window.OnBackInvokedCallback { if (TripEngine.editing) leave() else home() } }
    private var shown = false
    private var lastKey = ""
    /** What the search box is picking. */
    private enum class Pick { TRIP, STOP, START, END }
    private var pick = Pick.TRIP
    /** What the page under the map shows: the list of trips, where a new one goes, or the open trip. */
    internal enum class Page { LIST, NEW, TRIP }
    internal var page = Page.LIST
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
        map.onHold = { p, zoom -> holdDialog(p, zoom) }
        map.onPoint = { v -> pointDialog(v) }
        map.onWay = { x -> ways?.let { takeWay(it.all.indexOf(x)) } }
        root.addView(map, LinearLayout.LayoutParams(MATCH_PARENT, 0, 4f))
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        scroll = ScrollView(this).apply { addView(body) }
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 6f))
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
        if (resume || TripEngine.driving) page = Page.TRIP
        if (resume) TripEngine.beginEdit()
        resume = false
        refresh()
    }

    override fun onStop() {
        shown = false
        // The look-ups shouldn't wait for someone to come back.
        resume = TripEngine.editing
        TripEngine.endEdit()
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
        page = Page.TRIP
        otherStart = start.takeIf { !TripEngine.driving && it.at != null && here != null && Geo.km(it.at, here) > 25 }
        TripEngine.planTrip(
            Place(MapsShare.shortName(end.name), "From Google Maps", at.lat, at.lon),
            start = if (here == null) start.at?.let { Place(MapsShare.shortName(start.name), "", it.lat, it.lon) } else null, vias = vias,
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
        pick = Pick.TRIP
        search.hint = "Where to?"
        search.setText("")
        search.clearFocus()
        results.removeAllViews()
        map.free = false
    }

    private fun choose(p: Place) {
        val what = if (TripEngine.trip == null || (page != Page.TRIP && !TripEngine.editing)) Pick.TRIP else pick
        val kind = pickedKind
        clearSearch()
        page = Page.TRIP
        when (what) {
            Pick.TRIP -> swapTrip(p.name) { TripEngine.planTrip(p) }
            Pick.STOP -> if (kind != null) TripEngine.addStop(p, kind) else townOr(p) { TripEngine.addStop(p, it) }
            Pick.START -> TripEngine.startFrom(p)
            Pick.END -> TripEngine.reshape(ahead(), p)
        }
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
        val key = "${e.busy}|${e.error}|${e.driving}|${e.trip?.hashCode()}|${e.trip?.report?.at}|${e.plan?.hashCode()}|${e.wxNow}|${e.fuelPct()?.toInt()}|${e.truckAt}|${e.saved.hashCode()}|${e.editing}|${e.canUndo}|${ways?.hashCode()}|${ways?.now}|${e.startGapKm() > 5}|${e.guide}|${e.held}|$page|${e.opening}"
        if (key == lastKey) return
        lastKey = key
        body.removeAllViews()
        val edit = e.editing && e.trip != null
        if (!edit || e.error != null) ways = null
        if (edit && before == 0.0) before = e.trip!!.route.totalSec else if (!edit) before = 0.0
        map.edit = edit
        map.ways = ways?.others() ?: emptyList()
        // More map while working on it.
        val share = if (edit) 5.5f else if (page == Page.LIST) 3f else 4f
        (map.layoutParams as LinearLayout.LayoutParams).let {
            if (it.weight != share) {
                it.weight = share
                (scroll.layoutParams as LinearLayout.LayoutParams).weight = 10 - share
                map.requestLayout()
                scroll.requestLayout()
                scroll.scrollTo(0, 0)
            }
        }
        // Back leads to the list of trips first, then out of the app.
        val inside = edit || page != Page.LIST
        if (android.os.Build.VERSION.SDK_INT >= 33 && inside != backUsed) {
            backUsed = inside
            if (inside) onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, back)
            else onBackInvokedDispatcher.unregisterOnBackInvokedCallback(back)
        }
        e.error?.let { body.addView(label(it, 15f, Ink.RED).pad(0, 0, 0, 10)) }
        e.busy?.let { body.addView(label("$it…", 15f, Ink.ROUTE).pad(0, 0, 0, 10)) }
        val t = e.trip
        val p = e.plan
        if (!edit && page == Page.LIST) return tripList()
        if (!edit && page == Page.NEW) return newPage()
        if (t == null || p == null || (e.opening != null && !e.driving)) {
            // It failed, so there's no trip to show.
            if (e.busy == null) {
                page = Page.LIST
                tripList()
            }
            return
        }
        if (edit) return if (ways != null) wayList(t, ways!!) else editor(t)
        val total = t.route.totalKm - e.kmNow
        body.addView(button("All trips", false) { home() }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(44)).apply { bottomMargin = dp(6) })
        val mine = e.saved.firstOrNull { it.id == t.id }
        body.addView(label(mine?.title ?: t.dest.name, 24f, Ink.TEXT, true))
        if (mine != null && mine.name.isNotEmpty()) body.addView(label("To ${t.dest.name}", 15f, Ink.DIM))
        body.addView(label("Arrive ${e.timeAt(e.etaOf(t.route.totalKm, p.arrival), t.route.totalKm)}", 18f, Ink.TEXT).pad(0, 2, 0, 0))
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
                e.startFrom(s.at?.let { Place(if (s.name == "Your location") "Shared start" else name, "", it.lat, it.lon) })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        }
        // Sleeping "in Saskatoon" still needs an actual bed.
        t.vias.filter { it.night && it.km > e.kmNow && t.towns.any { x -> x.name == it.name } }.forEach { v ->
            body.addView(button("Suggest a hotel in ${v.name}", false) { nearDialog(StopKind.NIGHT, v.km, v.name, LatLon(v.lat, v.lon)) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        }
        viaText(t.vias)?.let { body.addView(label(it, 14f, Ink.TEXT).pad(0, 0, 0, 12)) }
        val go = button(if (e.paused) "Continue drive" else "Start drive", e.paused) { e.startDrive(); DriveService.start(this) }
        val arrive = button(if (t.arriveBy > 0) "By ${e.timeAt(t.arriveBy, t.route.totalKm)}" else "Arrive by…", false) { arriveDialog() }
        if (e.driving || e.paused) {
            body.addView(row(if (e.driving) button("End drive", true) { e.endDrive() } else go, button("Edit route", false) { e.beginEdit() }))
            body.addView(row(button("Add a stop", false) { addDialog() }, arrive).pad(0, 8, 0, 0))
            if (e.driving) body.addView(row(button("Filled up", false) { e.filledUp() }).pad(0, 8, 0, 0))
        } else {
            // Before leaving it's all about the plan: when, what for, and which road.
            body.addView(row(button("Save trip", true) { saveDialog(t) }, go))
            body.addView(label("Plan it", 16f, Ink.TEXT, true).pad(0, 16, 0, 8))
            body.addView(row(button("Leave: ${depart()}", false) { departDialog() }, arrive))
            body.addView(row(button("Add a meal", false) { mealDialog() }, button("Add an overnight", false) { spotDialog(StopKind.NIGHT) }).pad(0, 8, 0, 0))
            body.addView(row(button("Add another stop", false) { addDialog() }, button("Edit route", false) { e.beginEdit() }).pad(0, 8, 0, 14))
        }
        body.addView(row(
            button("Fuel ${e.fuelPct()?.toInt() ?: 100}%", false) { fuelDialog() },
            button(if (e.wxNow) "Weather: right now" else "Weather: as you drive", false) { e.toggleWx() },
        ).pad(0, 8, 0, 0))
        body.addView(button("Open in Google Maps", false) { openMaps() }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        body.addView(row(
            button("Directions: ${if (e.held) "paused" else e.guide.label}", false) { guideDialog() },
            button("Share my ETA", false) { shareEta() },
        ).pad(0, 8, 0, 0))
        body.addView(button("Info: road, position, altitude, time zone", false) { infoDialog() },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8); bottomMargin = dp(14) })
        fuelText()?.let { body.addView(label(it, 13f, Ink.DIM).pad(0, 0, 0, 12)) }
        Ahead.spareText(p)?.let { spare ->
            val leave = p.leaveBy?.takeIf { !e.driving && it > e.now() }
                ?.let { " Leave by ${e.timeAt(it, e.kmNow)} to keep half an hour in hand." } ?: ""
            body.addView(note("$spare.$leave", if ((p.spare ?: 0) < 0) Ink.RED else Ink.GREEN))
        }

        if (e.driving) Versus.words(e)?.let { (a, b) -> body.addView(note(if (a == "On plan") "On plan." else if (b.endsWith("the plan")) "$a $b." else "$a, $b.", Ink.DIM)) }
        if (p.waits.isNotEmpty()) body.addView(note("The arrival time counts ${p.waits.sumOf { it.minutes }} min for " +
            (if (p.waits.size == 1) "a fill-up" else "${p.waits.size} fill-ups") + ". You choose the station on the way.", Ink.DIM))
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

    /** The same numbers as the truck's info page, kept up to date while it's open. */
    private fun infoDialog() {
        val text = label("", 16f, Ink.TEXT)
        text.pad(24, 14, 24, 4)
        val fill = {
            Whereabouts.look(TripEngine)
            text.text = Whereabouts.lines(TripEngine).joinToString("\n\n") { "${it.name}\n${it.value}" }
        }
        fill()
        TripEngine.listen(fill)
        AlertDialog.Builder(this).setTitle("Info").setView(ScrollView(this).apply { addView(text) }).setPositiveButton("Close", null)
            .setOnDismissListener { TripEngine.unlisten(fill) }.show()
    }

    /** What the provinces report about the roads, in a line or two. */
    private fun roadsText(): String? {
        val e = TripEngine
        val t = e.trip ?: return null
        val r = t.report ?: return if (e.busy == null && com.jason.roadtrip.net.Roads.along(t.route).isNotEmpty()) "Road reports didn't load. Check 511 before you leave." else null
        val shut = r.roads.count { it.closed && it.to > e.kmNow }
        return listOfNotNull(
            if (shut > 0) "${if (shut == 1) "A closure is" else "$shut closures are"} reported on your route. Check 511 for the detour; this route doesn't avoid it." else null,
            "Roads at ${e.timeAt(r.at, e.kmNow)}: ${r.summary(e.kmNow, t.route.totalKm)}.",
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

    /** Back to the list. The open trip stays open. */
    private fun home() {
        clearSearch()
        page = Page.LIST
        refresh()
        scroll.scrollTo(0, 0)
    }

    private fun newPage() {
        body.addView(label("New trip", 22f, Ink.TEXT, true))
        body.addView(label("Search for where you're going above, or press and hold on the map. Then add the stops, meals, overnight and when you leave.", 15f, Ink.DIM).pad(0, 4, 0, 14))
        body.addView(button("Cancel", false) { home() }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** Another trip ends the drive that's on, so that takes a second tap. */
    private fun swapTrip(name: String, f: () -> Unit) {
        val to = TripEngine.trip?.dest?.name
        if (!TripEngine.driving || to == null) return f()
        menu("You're driving to $to", listOf("Go to $name instead" to f, "Keep going to $to" to {}))
    }

    private fun show(s: Saved, edit: Boolean = false) {
        gone = null
        clearSearch()
        page = Page.TRIP
        if (s.id == TripEngine.trip?.id) TripEngine.openTrip(s, edit) else swapTrip(s.title) { TripEngine.openTrip(s, edit) }
        refresh()
        scroll.scrollTo(0, 0)
    }

    /** Trips are kept as they're made. This gives one a name and goes back to the list. */
    private fun saveDialog(t: Trip) {
        val s = TripEngine.saved.firstOrNull { it.id == t.id } ?: return home()
        nameTrip(s, "Save this trip") {
            toast("Saved. It's in the list in the truck too.")
            home()
        }
    }

    private fun mealDialog() = menu("What kind of meal?", listOf(
        "Find food by name, such as A&W" to { findDialog() },
        "Fast food in a town" to { spotDialog(StopKind.FAST_FOOD) },
        "Restaurant in a town" to { spotDialog(StopKind.RESTAURANT) },
    ))

    private fun tripList() {
        body.addView(label("Trips", 22f, Ink.TEXT, true).pad(0, 0, 0, 10))
        body.addView(button("New trip", true) {
            clearSearch()
            page = Page.NEW
            refresh()
            search.requestFocus()
            getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(search, 0)
        }, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { bottomMargin = dp(14) })
        gone?.let { (s, at) ->
            body.addView(button("Undo: put back ${s.title}", false) { gone = null; TripEngine.putBack(s, at) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })
        }
        val open = TripEngine.trip?.id
        for (s in TripEngine.saved.sortedBy { if (it.id == open) 0 else 1 }) body.addView(savedRow(s, s.id == open))
        if (TripEngine.saved.isEmpty()) body.addView(label("Trips you plan are kept here, and you can pick one in the truck.", 15f, Ink.DIM))
        body.addView(button("Info: road, position, altitude, time zone", false) { infoDialog() },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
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

    // ---- saved trips ----

    /** The trip just deleted and where it was, until something else is opened. */
    private var gone: Pair<Saved, Int>? = null

    private fun savedRow(s: Saved, open: Boolean): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = ripple(box(0xFF16212C.toInt(), 10))
        setPadding(dp(14), dp(8), dp(8), dp(8))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(s.title, 16f, Ink.TEXT, true))
            if (s.detail.isNotEmpty()) addView(label(s.detail, 13f, Ink.DIM))
            if (open) addView(label(if (TripEngine.driving) "Driving now" else if (TripEngine.paused) "Paused on the way" else "Open now", 13f, Ink.GREEN))
            Versus.last(s.id)?.let { addView(label(it, 13f, Ink.DIM)) }
            if (s.depart > TripEngine.now()) addView(label("Leaving ${TripEngine.time(s.depart, java.util.TimeZone.getDefault().getOffset(s.depart * 1000) / 1000)}", 13f, Ink.DIM))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(button("Edit", false) { savedDialog(s, open) }, LinearLayout.LayoutParams(WRAP_CONTENT, dp(48)).apply { leftMargin = dp(8) })
        setOnClickListener { show(s) }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) }
    }

    private fun savedDialog(s: Saved, open: Boolean) = menu(s.title, listOfNotNull(
        "Edit the route and stops" to { show(s, true) },
        "Rename" to { renameDialog(s) },
        "Make a copy" to { TripEngine.copyTrip(s) },
        if (open) (if (TripEngine.driving) "End the drive and close it" else "Close it") to { TripEngine.clearTrip() } else null,
        "Delete" to {
            gone = s to TripEngine.saved.indexOfFirst { it.id == s.id }
            TripEngine.deleteTrip(s.id)
        },
    ))

    private fun renameDialog(s: Saved) = nameTrip(s, "Name this trip") {}

    private fun nameTrip(s: Saved, title: String, then: () -> Unit) {
        val f = EditText(this).apply { setText(s.title); isSingleLine = true; selectAll() }
        val pad = LinearLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(f, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        AlertDialog.Builder(this).setTitle(title).setView(pad).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                // Left as it was, it goes on following the destination.
                val name = f.text.toString().trim()
                if (name != s.title) TripEngine.renameTrip(s.id, name)
                then()
            }.show()
    }

    private fun menu(title: String, opts: List<Pair<String, () -> Unit>>) {
        AlertDialog.Builder(this).setTitle(title).setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }.show()
    }

    // ---- working on the route ----

    /** The ways to drive leg [leg]. [now] is the one the trip takes, or -1 for a road of the driver's own. */
    internal class Ways(val leg: Int, val title: String, val all: List<Way>, var now: Int) {
        fun others() = all.filterIndexed { i, _ -> i != now }
    }

    private fun ahead() = TripEngine.trip?.vias?.filter { it.km > TripEngine.kmNow } ?: emptyList()

    /** Back steps out of the choice of ways first, then out of editing. */
    private fun leave() {
        if (ways != null) {
            ways = null
            refresh()
        } else done()
    }

    private fun done() {
        ways = null
        if (pick != Pick.TRIP) clearSearch()
        TripEngine.endEdit()
    }

    /** Changes wait their turn: two at once would lose the first. */
    private fun change(f: () -> Unit) = if (TripEngine.changing) toast("Still working on the last change") else f()

    private fun editor(t: Trip) {
        val e = TripEngine
        val left = t.route.totalSec - t.route.secAt(e.kmNow)
        body.addView(label("${(t.route.totalKm - e.kmNow).toInt()} km, ${e.hm(left)} of driving", 18f, Ink.TEXT, true))
        val more = t.route.totalSec - before
        if (Math.abs(more) >= 60 && e.kmNow < 1) body.addView(label("${e.hm(Math.abs(more))} ${if (more > 0) "longer" else "shorter"} than before your changes", 14f, if (more > 0) Ink.AMBER else Ink.GREEN))
        body.addView(row(
            button("Other routes", false) { change { legDialog(t) } },
            button("Undo", false) { if (e.canUndo) e.undo() else toast("Nothing to undo") },
            button("Done", true) { done() },
        ).pad(0, 10, 0, 10))
        body.addView(label("Drag the route onto the road you want. Press and hold the map to add a stop there.", 14f, Ink.DIM).pad(0, 0, 0, 8))
        val stops = ahead().filter { it.stop }
        if (e.driving || e.kmNow >= 1) body.addView(place("From where you are", "", null))
        else body.addView(place("From ${t.start?.name ?: "your location"}", "Tap to change", null) { change { startDialog() } })
        for (v in ahead()) {
            val i = stops.indexOf(v)
            val moves = if (!v.stop) emptyList() else listOfNotNull(
                if (i > 0) "↑" to { e.reshape(Edits.move(ahead(), v, -1)) } else null,
                if (i < stops.size - 1) "↓" to { e.reshape(Edits.move(ahead(), v, 1)) } else null,
            )
            val name = if (v.stop) v.name else "Route point" + com.jason.roadtrip.core.Planner.townNear(t.towns, v.km).let { if (it.isEmpty()) "" else " near $it" }
            body.addView(place(name, if (v.past) "Going past, on the highway" else if (v.stop) v.kind.label else "Keeps the route on this road", v,
                moves + ("✕" to { e.reshape(ahead() - v) })) { change { pointDialog(v) } })
        }
        body.addView(place("To ${t.dest.name}", "Tap to change", null) { startPicking(Pick.END, "Where to instead?") })
        body.addView(button("Add a stop", false) { change { addDialog() } }, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)).apply { topMargin = dp(4) })
    }

    /** A line in the list of places, with small buttons on the right. */
    private fun place(name: String, detail: String, v: Via?, tools: List<Pair<String, () -> Unit>> = emptyList(), tap: (() -> Unit)? = null): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = ripple(box(0xFF16212C.toInt(), 10))
        setPadding(dp(14), dp(6), dp(6), dp(6))
        minimumHeight = dp(56)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(name, 16f, Ink.TEXT, v?.stop != false))
            if (detail.isNotEmpty()) addView(label(detail, 13f, Ink.DIM))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        for ((s, f) in tools) addView(button(s, false) { change(f) }.apply {
            contentDescription = "${when (s) { "↑" -> "Earlier"; "↓" -> "Later"; else -> "Remove" }}: $name"
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, 0, 0)
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(6) })
        if (tap != null) setOnClickListener { tap() }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(6) }
    }

    private fun startDialog() = menu("Where does it start?", listOf(
        "My location" to { TripEngine.startFrom(null) },
        "Search for a place" to { startPicking(Pick.START, "Where does it start?") },
    ))

    private fun pointDialog(v: Via) {
        val e = TripEngine
        val at = LatLon(v.lat, v.lon)
        menu(if (v.stop) v.name else "Route point", listOfNotNull(
            if (v.stop) "Change what it's for (${v.kind.label.lowercase()})" to { kindDialog(v.name) { e.setKind(at, it) } } else null,
            if (v.stop && !v.past && v.kind == StopKind.PASS && e.trip?.towns?.any { it.name == v.name } == true)
                "Go past ${v.name} instead" to { change { e.goPast(Place(v.name, "", v.lat, v.lon), at) } } else null,
            (if (v.stop) "Remove this stop" else "Remove this point") to { change { e.removeStop(at) } },
        ))
    }

    /** Pressing and holding the map. From far out that means a town, close up it means that very spot. */
    private fun holdDialog(p: LatLon, zoom: Double) {
        val e = TripEngine
        fun named(f: (Place) -> Unit) {
            toast("Looking up that spot")
            io.execute {
                val at = Search.at(p, zoom < 10)
                main.post { if (!isFinishing && !isDestroyed) change { f(at) } }
            }
        }
        if (e.trip == null || page != Page.TRIP && !e.editing) return menu("Here", listOf("Plan a trip to here" to { named { choose(it) } }))
        menu("Here", listOfNotNull(
            "Add a stop here" to { named { at -> townOr(at) { k -> change { e.addStop(at, k) } } } },
            "Run the route through here" to { change { e.pull(p, TripMapView.least(zoom), TripMapView.reach(zoom, p.lat), Double.NaN, null) } },
            if (e.driving || e.kmNow >= 1) null else "Start here" to { named { e.startFrom(it) } },
            "Make this the destination" to { named { e.reshape(ahead(), it) } },
        ))
    }

    /** Which part of the trip to look at, when there are stops on the way. */
    private fun legDialog(t: Trip) {
        val e = TripEngine
        val from = if (e.driving || e.kmNow >= 1) "Here" else t.start?.name ?: "Your location"
        val stops = ahead().filter { it.stop }
        val names = listOf(from) + stops.map { it.name } + t.dest.name
        val kms = listOf(e.kmNow) + stops.map { it.km } + t.route.totalKm
        if (stops.isEmpty()) return findWays(t, 0, "$from to ${t.dest.name}", kms[0], kms[1])
        menu("Which part?", (0..stops.size).map { i -> "${names[i]} to ${names[i + 1]}".let { n -> n to { findWays(t, i, n, kms[i], kms[i + 1]) } } })
    }

    private fun findWays(t: Trip, leg: Int, title: String, a: Double, b: Double) {
        toast("Looking for other routes")
        io.execute {
            val r = runCatching {
                val l = com.jason.roadtrip.core.Ways.sort(Router.ways(t.route.pointAt(a), t.route.pointAt(b)))
                Ways(leg, title, l, l.indexOfFirst { com.jason.roadtrip.core.Ways.same(it.route, t.route, a, b) })
            }
            main.post {
                // The trip may have changed while this was on its way.
                if (isFinishing || isDestroyed || TripEngine.trip?.route !== t.route || !TripEngine.editing) return@post
                val w = r.getOrNull() ?: return@post toast(r.exceptionOrNull()?.message ?: "That didn't work")
                if (w.all.size < 2 && w.now == 0) return@post toast("No other good route found. Drag the route where you want it.")
                ways = w
                refresh()
            }
        }
    }

    private fun wayList(t: Trip, w: Ways) {
        val e = TripEngine
        body.addView(label(w.title, 18f, Ink.TEXT, true))
        body.addView(label("Tap a route here or on the map.", 14f, Ink.DIM).pad(0, 2, 0, 8))
        val quickest = w.all.minOf { it.route.totalSec }
        var n = 0
        w.all.forEachIndexed { i, x ->
            val mark = if (i == w.now) "✓" else letter(n)
            if (i != w.now) n++
            val more = x.route.totalSec - quickest
            body.addView(place("$mark  ${e.hm(x.route.totalSec)}, ${x.route.totalKm.toInt()} km",
                listOf(x.roads, if (more < 60) "Quickest" else "${e.hm(more)} longer", if (i == w.now) "Your route now" else "").filter { it.isNotEmpty() }.joinToString(". "), null) { takeWay(i) })
        }
        if (w.now < 0) body.addView(note("Right now this part follows a road you chose yourself. Picking one of these replaces it.", Ink.DIM))
        body.addView(row(button("Undo", false) { if (e.canUndo) { ways = null; e.undo() } else toast("Nothing to undo") },
            button("Back to editing", true) { leave() }).pad(0, 6, 0, 0))
    }

    /** [i] counts all the ways listed. */
    internal fun takeWay(i: Int) = change {
        val w = ways ?: return@change
        if (i == w.now) return@change
        w.now = i
        TripEngine.reshape(Edits.shape(ahead(), w.leg, w.all[i].through))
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
            .setItems(arrayOf("Find food or a place on the road ahead", "Fast food in a town", "Restaurant in a town", "Gas", "Break", "Overnight (suggests hotels)", "A town or a place I know")) { _, i ->
                val w = i - 1
                if (i == 0) findDialog() else if (w == kinds.size) startAddingStop(null) else spotDialog(kinds[w])
            }.show()
    }

    /** Looks along the road ahead: first what for, then which part of it. */
    private fun findDialog() {
        val names = (TripEngine.favourites + Hunt.TYPES.map { it.name } + TripEngine.hunts).distinctBy { it.lowercase() }
        AlertDialog.Builder(this).setTitle("What are you looking for?").setItems((names + "Type a name…").toTypedArray()) { _, w ->
            if (w < names.size) whereDialog(Hunt.what(names[w])) else {
                val box = EditText(this).apply { hint = "A&W, Costco, playground…"; isSingleLine = true }
                AlertDialog.Builder(this).setTitle("Find on the road ahead").setView(box).setNegativeButton("Cancel", null)
                    .setPositiveButton("Next") { _, _ -> if (box.text.isNotBlank()) whereDialog(Hunt.what(box.text.toString())) }.show()
            }
        }.setNeutralButton("Edit favourites") { _, _ -> favouritesDialog() }.show()
    }

    private fun favouritesDialog() {
        val box = EditText(this).apply {
            setText(TripEngine.favourites.joinToString("\n"))
            minLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        AlertDialog.Builder(this).setTitle("Favourites, one on each line").setMessage("The first four show in the truck.").setView(box)
            .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ -> TripEngine.favourites = box.text.toString().split("\n") }.show()
    }

    private fun whereDialog(what: Hunt.What) {
        val all = Hunt.Where.entries
        AlertDialog.Builder(this).setTitle("${what.name}: where?").setItems(all.map {
            Hunt.label(TripEngine, it) + if (it.min == 0 || TripEngine.driving) "" else " of driving"
        }.toTypedArray()) { _, w -> findAhead(what, all[w]) }.show()
    }

    private fun findAhead(what: Hunt.What, where: Hunt.Where) {
        val e = TripEngine
        val r = e.trip?.route ?: return
        if (what.tags.isEmpty()) e.hunted(what.name)
        toast("Looking for ${what.name.lowercase().let { if (what.tags.isEmpty()) what.name else it }}")
        io.execute {
            val f = runCatching { Hunt.search(e, what).let { it to Hunt.measure(e, r, it, where) } }
            main.post {
                if (isFinishing || isDestroyed || e.trip?.route !== r) return@post
                val (all, adds) = f.getOrNull() ?: return@post toast("Search isn't answering. Check your connection.")
                for ((h, m) in adds) h.addsMin = m
                val l = Hunt.list(e, all, where)
                if (l.isEmpty()) return@post toast("Nothing found there. Try another part of the road.")
                val fresh = what.tags.isEmpty() && e.favourites.none { it.equals(what.name, true) }
                AlertDialog.Builder(this).setTitle("${what.name}, ${Hunt.label(e, where).replaceFirstChar { it.lowercase() }}")
                    .setItems(l.map { h -> "${h.title()}\n${listOf(e.timeAt(Hunt.eta(e, h.km), h.km), h.offText(), "${Math.round(h.km - e.kmNow)} km", h.street()).filter { it.isNotEmpty() }.joinToString(" · ")}" }.toTypedArray()) { _, w ->
                        Hunt.take(e, l[w])
                        toast("Added ${l[w].title()}")
                    }.apply { if (fresh) setNeutralButton("Make ${what.name} a favourite") { _, _ -> e.favourites = e.favourites + what.name } }.show()
            }
        }
    }

    /** A town can be gone past or into. Anything else is just a stop. */
    private fun townOr(p: Place, f: (StopKind) -> Unit) {
        if (p.type !in listOf("city", "town", "village", "hamlet")) return kindDialog(p.name, f)
        menu(p.name, listOf(
            "Go past ${p.name}\nStays on the highway. You can still look for food there." to { change { TripEngine.goPast(p)?.let { toast(it) } } },
            "Go into ${p.name}\nRuns the route through the centre." to { f(StopKind.PASS) },
            "Stop there" to { kindDialog(p.name, f) },
        ))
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
                    .setItems((l.map { "${it.place.name}\n${it.offText()}" } + "Search by name around $name").toTypedArray()) { _, w ->
                        if (w == l.size) return@setItems nameDialog(km, name, replace)
                        val p = l[w].place
                        if (kind == StopKind.NIGHT) hotelDialog(p) { TripEngine.moveStop(replace, p, kind) } else TripEngine.moveStop(replace, p, kind)
                    }.show()
            }
        }
    }

    /** Looks for a place by name around a stop or town, such as every A&W in a city. */
    private fun nameDialog(km: Double, name: String, own: LatLon? = null) {
        val box = EditText(this).apply {
            hint = "A&W, Costco, playground…"
            isSingleLine = true
            setText(TripEngine.hunts.firstOrNull() ?: "")
            selectAll()
        }
        AlertDialog.Builder(this).setTitle("Search around $name").setView(box)
            .setPositiveButton("Search") { _, _ -> hunt(box.text.toString(), km, name, own) }.setNegativeButton("Cancel", null).show()
    }

    private fun hunt(q: String, km: Double, name: String, own: LatLon?) {
        val r = TripEngine.trip?.route ?: return
        if (q.isBlank()) return
        TripEngine.hunted(q)
        toast("Looking for $q around $name")
        io.execute {
            val f = runCatching { Search.named(r, km, q, TripEngine.kmNow, TripEngine.trip?.pois ?: emptyList()) }
            main.post {
                if (isFinishing || isDestroyed) return@post
                val l = f.getOrDefault(emptyList())
                if (l.isEmpty()) return@post toast(if (f.isSuccess) "No $q on the map around $name" else "Search isn't answering. Check your connection.")
                AlertDialog.Builder(this).setTitle("$q around $name")
                    .setItems(l.mapIndexed { i, n -> (if (i == 0 && l.size > 1) "Best pick: " else "") + "${n.place.name}\n${n.offText()}" + (if (n.place.detail.isEmpty()) "" else "\n${n.where()}") }.toTypedArray()) { _, w ->
                        val p = l[w].place
                        val old = TripEngine.addFound(p, Search.kindOf(p), own)
                        toast(if (old == null) "Added ${p.name}" else "${p.name} instead of $old")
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
        pickedKind = kind
        startPicking(Pick.STOP, "Where do you want to stop?")
    }

    private fun startPicking(what: Pick, hint: String) {
        pick = what
        search.hint = hint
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
        opts += "Search around here" to { nameDialog(i.km, i.name, at) }
        opts += "Navigate there in Google Maps" to go
        val town = TripEngine.trip?.let { t -> t.vias.any { it.lat == at.lat && it.lon == at.lon && !it.past } && t.towns.any { it.name == i.name } } == true
        if (town && kind == StopKind.PASS) opts += "Go past ${i.name} instead" to { TripEngine.goPast(Place(i.name, "", at.lat, at.lon), at) }
        opts += "Change what it's for (${kind.label.lowercase()})" to { kindDialog(i.name) { TripEngine.setKind(at, it) } }
        opts += "Remove this stop" to { TripEngine.removeStop(at) }
        AlertDialog.Builder(this).setTitle(i.name).setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }.show()
    }

    private fun skipDialog(i: Ahead.Item, s: Stop, go: () -> Unit) {
        val opts = ArrayList<Pair<String, () -> Unit>>()
        if (s.real) opts += "Guide me there" to { TripEngine.guideTo(s) }
        opts += "Navigate there in Google Maps" to go
        opts += "Skip this stop\n${Ahead.skipText(s)}" to { TripEngine.skip(s) }
        opts += "Search around here" to { nameDialog(s.km, s.town.ifEmpty { s.name }) }
        if (s.fuel) opts += "Another gas station around here" to { nearDialog(StopKind.FUEL, s.km, s.town.ifEmpty { s.name }) }
        if (s.rest) {
            opts += "Fast food around here instead" to { nearDialog(StopKind.FAST_FOOD, s.km, s.town.ifEmpty { s.name }) }
            opts += "Restaurant around here instead" to { nearDialog(StopKind.RESTAURANT, s.km, s.town.ifEmpty { s.name }) }
        }
        AlertDialog.Builder(this).setTitle(i.name).setItems(opts.map { it.first }.toTypedArray()) { _, w -> opts[w].second() }.show()
    }

    /** The clock at home, shown beside the local one when they differ. */
    private fun homeDialog() {
        AlertDialog.Builder(this).setTitle("Home time").setItems(Zones.homes.map { Zones.name(it) }.toTypedArray()) { _, w ->
            TripEngine.setHome(Zones.homes[w])
            toast("Home is on ${Zones.name(Zones.homes[w])}")
        }.show()
    }

    /** The time picked is local time at the destination. */
    private fun arriveDialog() {
        val t = TripEngine.trip ?: return
        val zone = java.time.ZoneOffset.ofTotalSeconds(t.offsetAt(t.route.totalKm, TripEngine.plan?.arrival ?: TripEngine.now()))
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
        box.addView(button("Home time: ${Zones.name(TripEngine.homeZone).removeSuffix(" time")}", false) { homeDialog() })
        val looks = com.jason.roadtrip.render.Theme.entries
        box.addView(button("Truck screen theme: ${TripEngine.theme.label}", false) {
            AlertDialog.Builder(this).setTitle("Truck screen theme").setItems(looks.map { "${it.label}\n${it.detail}" }.toTypedArray()) { _, w ->
                TripEngine.wear(looks[w])
                toast("The truck screen now wears ${looks[w].label}")
            }.show()
        })
        fun gauges() = "Between the gauges: ${if (TripEngine.clusterInfo) "turns, next stop, warnings" else "turns only"}"
        box.addView(button(gauges(), false) {}.apply {
            setOnClickListener {
                TripEngine.showOnCluster(!TripEngine.clusterInfo)
                text = gauges()
            }
        })
        val tank = field("Tank size (L)", n(s.tankL))
        val per = field("Highway fuel use at 100 km/h (L/100 km)", n(s.per100))
        val warn = field("Fuel warning on the truck screen at (%)", n(s.fuelWarnPct))
        val res = field("Keep in reserve, warning turns red at (%)", n(s.reservePct))
        fun check(t: String, on: Boolean) = android.widget.CheckBox(this).apply {
            text = t
            isChecked = on
            box.addView(this)
        }
        val fuels = check("Put fuel stops in the plan. Otherwise the truck screen warns you and you choose a station.", s.autoFuel)
        val price = field("Fuel price ($ per L)", n(s.price))
        val every = field("Rest reminder every (minutes of driving)", "${s.breakEveryMin}")
        val again = field("Ask again after \"I'm good\" (minutes)", "${s.askAgainMin}")
        val asks = check("Ask if I want a rest", s.askRest)
        val auto = check("Put breaks in the plan at that interval", s.autoBreaks)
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
                    fast.d(s.fastMin.toDouble(), 0.0, 180.0).toInt(), meal.d(s.mealMin.toDouble(), 0.0, 300.0).toInt(), auto.isChecked,
                    fuels.isChecked, asks.isChecked, again.d(s.askAgainMin.toDouble(), 5.0, 240.0).toInt(),
                    maxOf(warn.d(s.fuelWarnPct, 0.0, 90.0), res.d(s.reservePct, 0.0, 60.0)),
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
                main.post { toast("Update failed: ${e.message}" + if (e is java.io.IOException) ". If the signal is good, try with the VPN off." else "") }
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

/**
 * The route map on the phone: drag, pinch, double-tap to go back to the whole route, press and hold
 * to use a spot. While editing, the route itself can be dragged onto another road.
 */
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

    var edit = false
        set(v) {
            field = v
            ren.edit = v
        }
    var ways: List<Way> = emptyList()
        set(v) {
            if (v == field) return
            field = v
            ren.ways = v
            if (v.isNotEmpty()) free = false
            invalidate()
        }
    var onHold: (LatLon, Double) -> Unit = { _, _ -> }
    var onPoint: (Via) -> Unit = { }
    /** Given the way that was tapped. */
    var onWay: (Way) -> Unit = { }

    /** A piece of the route, or a point on it, under the finger. */
    private class Grab(val km: Double, val moving: Via?, val x: Float, val y: Float) {
        var moved = false
        var nowX = x
        var nowY = y
    }
    private var grab: Grab? = null
    private val slop = android.view.ViewConfiguration.get(c).scaledTouchSlop

    private fun ahead() = TripEngine.trip?.vias?.filter { it.km > TripEngine.kmNow } ?: emptyList()
    private fun away(q: LatLon, x: Float, y: Float) = ren.away(q, x, y, width, height)

    /** What a finger at this spot would take hold of. */
    private fun grabAt(x: Float, y: Float): Grab? {
        val t = TripEngine.trip ?: return null
        if (!edit || ways.isNotEmpty() || TripEngine.changing) return null
        // Stops have names, so they don't slide around; a tap on one opens its menu instead.
        if (ahead().any { it.stop && away(LatLon(it.lat, it.lon), x, y) < 20 }) return null
        ahead().filter { !it.stop }.minByOrNull { away(LatLon(it.lat, it.lon), x, y) }
            ?.takeIf { away(LatLon(it.lat, it.lon), x, y) < 24 }?.let { return Grab(it.km, it, x, y) }
        val s = t.route.snap(ren.at(x, y, width, height), TripEngine.kmNow)
        return if (away(t.route.pointAt(s.km), x, y) < 20) Grab(s.km, null, x, y) else null
    }

    /** True when the finger is busy with the route, so the map stays still. */
    private fun pulling(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> grab = grabAt(e.x, e.y)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                val had = grab != null
                grab = null
                if (had) invalidate()
                return false
            }
            MotionEvent.ACTION_MOVE -> grab?.let {
                if (!it.moved && kotlin.math.hypot(e.x - it.x, e.y - it.y) > slop) it.moved = true
                it.nowX = e.x
                it.nowY = e.y
                free = true
                invalidate()
            }
            MotionEvent.ACTION_UP -> grab?.let {
                grab = null
                val p = ren.at(e.x, e.y, width, height)
                val zoom = ren.cam.zoom + ln(ren.tileSize() / 256.0) / ln(2.0)
                if (it.moved) TripEngine.pull(p, least(zoom), reach(zoom, p.lat, resources.displayMetrics.density), it.km, it.moving)
                else if (it.moving != null) onPoint(it.moving) else onHold(p, zoom)
                invalidate()
                return true
            }
        }
        return grab != null
    }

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

        override fun onLongPress(e: MotionEvent) {
            if (TripEngine.guiding || ways.isNotEmpty()) return
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            onHold(ren.at(e.x, e.y, width, height), ren.cam.zoom + ln(ren.tileSize() / 256.0) / ln(2.0))
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (!edit) return true
            if (ways.isNotEmpty()) {
                val p = ren.at(e.x, e.y, width, height)
                ways.minByOrNull { w -> away(w.route.pointAt(w.route.snap(p).km), e.x, e.y) }
                    ?.takeIf { w -> away(w.route.pointAt(w.route.snap(p).km), e.x, e.y) < 28 }?.let { onWay(it) }
            } else ahead().filter { it.stop }.minByOrNull { away(LatLon(it.lat, it.lon), e.x, e.y) }
                ?.takeIf { away(LatLon(it.lat, it.lon), e.x, e.y) < 24 }?.let { onPoint(it) }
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
        if (pulling(e)) return true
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
            // While working on a stretch up close, the map stays put.
            if (!edit) free = false
        }
        val banner = if (e.guiding && !edit) 120 * d else 0f
        if (free && e.guiding && !edit && System.currentTimeMillis() - freeAt > 20_000) free = false
        if (!free && !edit && e.closeUp()) {
            ren.cam.fit(TripRenderer.closeUp(e), RectF(34 * d, banner + 30 * d, width - 34 * d, height - 30 * d), width, height, ren.tileSize(), 16.0)
        } else if (!free) {
            val pts = t?.route?.pts?.let { p -> p.filterIndexed { i, _ -> i % (p.size / 400).coerceAtLeast(1) == 0 } + p.last() }
                ?.plus(ways.flatMap { w -> w.route.pts.filterIndexed { i, _ -> i % 50 == 0 } })
            if (pts != null) ren.cam.fit(pts, RectF(34 * d, banner + 34 * d, width - 34 * d, height - 30 * d), width, height, ren.tileSize())
            else TripEngine.here?.let { ren.cam.fit(listOf(it), RectF(0f, 0f, width.toFloat(), height.toFloat()), width, height, ren.tileSize(), 9.0) }
        }
        ren.map(c, width, height, RectF(0f, 0f, width.toFloat(), height.toFloat()))
        ren.route(c, width, height, e)
        grab?.takeIf { it.moved }?.let { g ->
            val r = t?.route ?: return@let
            val near = if (g.moving != null) ahead().filter { it !== g.moving } else ahead()
            // Tied to the route a little way off on both sides, or to the next point if that's closer.
            val a = maxOf(near.lastOrNull { it.km < g.km }?.km ?: e.kmNow, g.km - r.totalKm * .08)
            val b = minOf(near.firstOrNull { it.km > g.km }?.km ?: r.totalKm, g.km + r.totalKm * .08)
            ren.pulled(c, width, height, g.nowX, g.nowY, listOf(r.pointAt(a), r.pointAt(b)))
        }
        if (e.guiding && !edit) ren.turn(c, RectF(8 * d, 8 * d, width - 8 * d, banner), e)
    }

    companion object {
        /** From far out a finger covers kilometres, so only bigger roads can be meant. */
        fun least(zoom: Double) = if (zoom < 8.5) "primary" else if (zoom < 11) "secondary" else if (zoom < 13.5) "tertiary" else null

        /** About a finger's width, in km. */
        fun reach(zoom: Double, lat: Double, dp: Float = 2.6f) = 40.0 * dp * 40075 * kotlin.math.cos(Math.toRadians(lat)) / (256 * Math.pow(2.0, zoom))
    }

    fun close() = tiles.close()
}

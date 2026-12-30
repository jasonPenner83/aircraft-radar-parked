package com.jason.roadtrip.car

import android.os.Handler
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import com.jason.roadtrip.Ahead
import com.jason.roadtrip.DriveService
import com.jason.roadtrip.Guide
import com.jason.roadtrip.R
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.net.Search
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.Hunt
import com.jason.roadtrip.render.CarLayout
import com.jason.roadtrip.render.Theme
import androidx.core.graphics.drawable.IconCompat
import java.util.concurrent.Executors

/** What's coming up, in order. Tapping a stop (or the destination) opens it in Google Maps. */
class AheadScreen(ctx: CarContext) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        val items = Ahead.forCar(TripEngine)
        if (items.isEmpty()) list.setNoItemsMessage("No trip planned")
        for (i in items) {
            val row = Row.Builder().setTitle(i.title).addText(i.detail).setImage(
                icon(when (i.kind) {
                    Ahead.Kind.FUEL -> R.drawable.ic_fuel
                    Ahead.Kind.BREAK -> R.drawable.ic_cup
                    Ahead.Kind.STOP, Ahead.Kind.NIGHT -> kindIcon(i.own ?: StopKind.PASS)
                    Ahead.Kind.ROAD -> R.drawable.ic_warn
                    Ahead.Kind.ARRIVE -> R.drawable.ic_flag
                    else -> R.drawable.ic_cloud
                }), Row.IMAGE_TYPE_ICON)
            if (i.stop != null) row.setBrowsable(true).setOnClickListener { screenManager.push(StopScreen(carContext, i)) }
            else if (i.own != null && i.own != StopKind.PASS && i.nav != null) row.setBrowsable(true).setOnClickListener { screenManager.push(OwnScreen(carContext, i)) }
            else if (i.nav != null) row.setOnClickListener { navigate(carContext, i.nav, i.name) }
            list.addItem(row.build())
        }
        return ListTemplate.Builder().setTitle("Ahead").setHeaderAction(Action.BACK)
            .setActionStrip(ActionStrip.Builder().addAction(Action.Builder().setIcon(icon(R.drawable.ic_cloud))
                .setOnClickListener { toggleWeather(carContext) }.build()).build())
            .setSingleList(list.build()).build()
    }
}

internal fun toggleWeather(c: CarContext) {
    TripEngine.toggleWx()
    CarToast.makeText(c, if (TripEngine.wxNow) "Map shows the weather right now" else "Map shows the weather when you get there", CarToast.LENGTH_SHORT).show()
}

internal fun kindIcon(k: StopKind) = when (k) {
    StopKind.PASS -> R.drawable.ic_pin
    StopKind.BREAK -> R.drawable.ic_cup
    StopKind.FUEL -> R.drawable.ic_fuel
    StopKind.FAST_FOOD -> R.drawable.ic_burger
    StopKind.RESTAURANT -> R.drawable.ic_meal
    StopKind.NIGHT -> R.drawable.ic_bed
}

/** Add a stop on the way, or go somewhere else. */
class MenuScreen(ctx: CarContext) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        for (k in listOf(StopKind.FAST_FOOD, StopKind.RESTAURANT, StopKind.FUEL, StopKind.BREAK, StopKind.NIGHT)) {
            list.addItem(Row.Builder().setTitle(if (k == StopKind.BREAK) "Break stop" else if (k == StopKind.NIGHT) "Place to sleep" else k.label)
                .setImage(icon(kindIcon(k)), Row.IMAGE_TYPE_ICON).setBrowsable(true)
                .setOnClickListener { screenManager.push(SpotScreen(carContext, k)) }.build())
        }
        list.addItem(Row.Builder().setTitle("New destination").setImage(icon(R.drawable.ic_search), Row.IMAGE_TYPE_ICON).setBrowsable(true)
            .setOnClickListener { screenManager.push(FindScreen(carContext)) }.build())
        return ListTemplate.Builder().setTitle("Add a stop").setHeaderAction(Action.BACK)
            .setSingleList(list.build()).build()
    }
}

/** Everything that doesn't need a button on the map. Six rows is all Android Auto allows on the road. */
class MoreScreen(ctx: CarContext, private val open: (CarLayout.Side) -> Unit, private val whole: () -> Unit) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        val trip = TripEngine.trip != null
        fun show(s: CarLayout.Side) {
            open(s)
            screenManager.popToRoot()
        }
        if (trip) {
            list.addItem(line("Find food or a place", "By name or kind, anywhere on the road ahead", R.drawable.ic_burger, true) {
                screenManager.push(HuntScreen(carContext) { show(CarLayout.Side.FIND) })
            })
            list.addItem(line("Add a stop", "Food, fuel or sleep in a town you pick, or a new destination", R.drawable.ic_search, true) { screenManager.push(MenuScreen(carContext)) })
            list.addItem(line("Fuel", "Stations ahead, and whether the tank lasts", R.drawable.ic_fuel) { show(CarLayout.Side.FUEL) })
            list.addItem(line("Whole route", "The compass button goes back to the truck", R.drawable.ic_route) {
                whole()
                screenManager.popToRoot()
            })
        }
        list.addItem(line("Info", "Road, position, altitude, province and time zone", R.drawable.ic_info) { show(CarLayout.Side.INFO) })
        list.addItem(line("Settings", "Directions, rest reminder, fuel warning and looks", R.drawable.ic_auto, true) { screenManager.push(SettingsScreen(carContext)) })
        return page("Menu", list)
    }
}

private fun Screen.line(title: String, text: String, image: Int, opens: Boolean = false, tap: () -> Unit): Row =
    Row.Builder().setTitle(title).addText(text).setImage(icon(image), Row.IMAGE_TYPE_ICON).setBrowsable(opens).setOnClickListener(tap).build()

private fun page(title: String, list: ItemList.Builder): Template =
    ListTemplate.Builder().setTitle(title).setHeaderAction(Action.BACK).setSingleList(list.build()).build()

/** What to look for along the road ahead. The keyboard only opens while parked, so favourites and kinds can be tapped. */
class HuntScreen(ctx: CarContext, private val done: () -> Unit) : Screen(ctx) {
    private fun go(w: Hunt.What) {
        if (w.name.isBlank()) return
        Hunt.start(TripEngine, w)
        done()
    }

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        for (w in choices()) list.addItem(Row.Builder().setTitle(w.name)
            .setImage(icon(if (w.tags.isEmpty()) R.drawable.ic_search else when (w.name) { "Coffee" -> R.drawable.ic_cup; "Restaurant" -> R.drawable.ic_meal; else -> R.drawable.ic_burger }), Row.IMAGE_TYPE_ICON)
            .setOnClickListener { go(w) }.build())
        return SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(s: String) = Unit
            override fun onSearchSubmitted(s: String) = go(Hunt.what(s))
        }).setHeaderAction(Action.BACK).setSearchHint("Find on the road ahead").setShowKeyboardByDefault(false).setItemList(list.build()).build()
    }

    companion object {
        /** Six fit: the first four favourites, then kinds of places, then what was looked for before. */
        fun choices(): List<Hunt.What> {
            val fav = TripEngine.favourites.take(4).map { Hunt.What(it) }
            return (fav + Hunt.TYPES + (TripEngine.hunts + NamedScreen.COMMON).map { Hunt.What(it) }).distinctBy { it.name.lowercase() }.take(6)
        }
    }
}

/** What can be changed from the truck. The phone has the rest. */
class SettingsScreen(ctx: CarContext) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        val s = TripEngine.settings
        val talking = TripEngine.guide == Guide.VOICE && !TripEngine.held
        list.addItem(line("Spoken directions", if (talking) "On" else "Off", if (talking) R.drawable.ic_voice else R.drawable.ic_mute) {
            TripEngine.setGuide(if (talking) Guide.SILENT else Guide.VOICE)
            invalidate()
        })
        list.addItem(line("Rest reminder", if (s.askRest) "Every ${TripEngine.hm(s.breakEveryMin * 60.0)}" else "Off", R.drawable.ic_cup, true) {
            screenManager.push(RestSettings(carContext))
        })
        list.addItem(line("Fuel warning", "At ${s.fuelWarnPct.toInt()}%, red at ${s.reservePct.toInt()}%", R.drawable.ic_fuel, true) { screenManager.push(FuelSettings(carContext)) })
        list.addItem(line("Theme", TripEngine.theme.label, R.drawable.ic_auto, true) { screenManager.push(ThemeScreen(carContext)) })
        val plain = TripEngine.theme == Theme.STANDARD
        val (look, image) = when (TripEngine.look) {
            TripEngine.Look.AUTO -> "Light by day, dark by night" to R.drawable.ic_auto
            TripEngine.Look.LIGHT -> "Always light" to R.drawable.ic_light
            TripEngine.Look.DARK -> "Always dark" to R.drawable.ic_dark
        }
        list.addItem(line("Light or dark", if (plain) look else "${TripEngine.theme.label} is always dark", if (plain) image else R.drawable.ic_dark) {
            if (plain) TripEngine.nextLook()
            invalidate()
        })
        return page("Settings", list)
    }
}

/** The choice after [now], back to the first after the last one. */
internal fun next(now: Int, l: List<Int>) = l.firstOrNull { it > now } ?: l.first()

/** Each tap goes to the next value, so there's no further screen to open while driving. */
class RestSettings(ctx: CarContext) : Screen(ctx) {
    private fun set(s: Settings) {
        TripEngine.updateSettings(s)
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val s = TripEngine.settings
        val list = ItemList.Builder()
        list.addItem(line("Ask if I want a rest", if (s.askRest) "On" else "Off", R.drawable.ic_cup) { set(s.copy(askRest = !s.askRest)) })
        list.addItem(line("Time between reminders", "${TripEngine.hm(s.breakEveryMin * 60.0)} of driving. Tap to change.", R.drawable.ic_pace) {
            set(s.copy(breakEveryMin = next(s.breakEveryMin, listOf(60, 90, 120, 150, 180, 240))))
        })
        list.addItem(line("Ask again after \"I'm good\"", "In ${TripEngine.hm(s.askAgainMin * 60.0)}. Tap to change.", R.drawable.ic_pace) {
            set(s.copy(askAgainMin = next(s.askAgainMin, listOf(10, 15, 20, 30, 45, 60))))
        })
        return page("Rest reminder", list)
    }
}

class FuelSettings(ctx: CarContext) : Screen(ctx) {
    private fun set(s: Settings) {
        TripEngine.updateSettings(s)
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val s = TripEngine.settings
        val warn = s.fuelWarnPct.toInt()
        val red = s.reservePct.toInt()
        val list = ItemList.Builder()
        list.addItem(line("Warn at", "$warn% in the tank. Tap to change.", R.drawable.ic_fuel) {
            set(s.copy(fuelWarnPct = next(warn, listOf(20, 25, 30, 35, 40, 50).filter { it > red }).toDouble()))
        })
        list.addItem(line("Turns red at", "$red% in the tank. Tap to change.", R.drawable.ic_warn) {
            set(s.copy(reservePct = next(red, listOf(5, 10, 15, 20, 25).filter { it < warn }).toDouble()))
        })
        list.addItem(line("Put fuel stops in the plan", if (s.autoFuel) "On. There is no warning then." else "Off. You choose a station when the warning comes.", R.drawable.ic_flag) {
            set(s.copy(autoFuel = !s.autoFuel))
        })
        return page("Fuel warning", list)
    }
}

/** Looks for this screen. Tapping one puts it on and goes back to the map. */
class ThemeScreen(ctx: CarContext) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        for (t in Theme.entries.take(6)) list.addItem(Row.Builder().setTitle(if (t == TripEngine.theme) "${t.label} (on now)" else t.label).addText(t.detail)
            .setImage(CarIcon.Builder(IconCompat.createWithBitmap(t.swatch())).build(), Row.IMAGE_TYPE_LARGE).setOnClickListener {
                TripEngine.wear(t)
                screenManager.popToRoot()
            }.build())
        return ListTemplate.Builder().setTitle("Theme").setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }
}

/** One of the driver's own stops: find a real place for it, or drop it. */
class OwnScreen(ctx: CarContext, private val i: Ahead.Item) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        val at = i.nav
        val kind = i.own
        if (at != null && kind != null) {
            list.addItem(Row.Builder().setTitle(if (kind == StopKind.NIGHT) "Suggest hotels around here" else "Pick another place around here")
                .setImage(icon(kindIcon(kind)), Row.IMAGE_TYPE_ICON).setBrowsable(true)
                .setOnClickListener { screenManager.push(NearScreen(carContext, kind, Ahead.Spot(i.km, i.name, i.time, ""), at)) }.build())
            list.addItem(around(i, at))
            list.addItem(Row.Builder().setTitle("Remove this stop").setOnClickListener {
                TripEngine.removeStop(at)
                screenManager.popToRoot()
            }.build())
            list.addItem(Row.Builder().setTitle("Navigate there in Google Maps").setImage(icon(R.drawable.ic_nav), Row.IMAGE_TYPE_ICON)
                .setOnClickListener { navigate(carContext, at, i.name) }.build())
        }
        return ListTemplate.Builder().setTitle(i.name).setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }
}

/** Towns coming up, with the time you'd be there. */
class SpotScreen(ctx: CarContext, private val kind: StopKind) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder().setNoItemsMessage("No towns ahead")
        for (s in Ahead.spots(TripEngine, kind, 6)) {
            list.addItem(Row.Builder().setTitle(s.name).addText(s.detail).setBrowsable(true)
                .setOnClickListener { screenManager.push(NearScreen(carContext, kind, s)) }.build())
        }
        return ListTemplate.Builder().setTitle("${kind.label}: where?").setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }
}

/** Places of one kind near a town. Tapping one adds it to the trip. */
class NearScreen(ctx: CarContext, private val kind: StopKind, private val spot: Ahead.Spot, private val replace: LatLon? = null) : Screen(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private var found: List<Search.Near>? = null
    private var note = "Nothing mapped here"

    init {
        TripEngine.trip?.route?.let { r ->
            Thread {
                val l = runCatching { Search.near(r, spot.km, kind, TripEngine.trip?.pois ?: emptyList()) }
                main.post {
                    if (l.isFailure) note = "Search isn't answering. Check the signal."
                    found = l.getOrDefault(emptyList())
                    invalidate()
                }
            }.start()
        }
    }

    override fun onGetTemplate(): Template {
        val t = ListTemplate.Builder().setTitle(spot.name).setHeaderAction(Action.BACK)
            .setActionStrip(ActionStrip.Builder().addAction(Action.Builder().setIcon(icon(R.drawable.ic_search)).setOnClickListener {
                // Takes this screen's place: Android Auto only allows so many on top of each other.
                val m = screenManager
                m.pop()
                m.push(NamedScreen(carContext, spot, replace))
            }.build()).build())
        val l = found ?: return t.setLoading(true).build()
        val list = ItemList.Builder().setNoItemsMessage(note)
        for (n in l.take(6)) {
            list.addItem(Row.Builder().setTitle(n.place.name).addText(n.offText())
                .setImage(icon(kindIcon(kind)), Row.IMAGE_TYPE_ICON).setOnClickListener {
                    TripEngine.moveStop(replace, n.place, kind)
                    CarToast.makeText(carContext, "Added ${n.place.name}", CarToast.LENGTH_SHORT).show()
                    screenManager.popToRoot()
                }.build())
        }
        return t.setSingleList(list.build()).build()
    }
}

/** The way into a search by name around one stop. */
private fun Screen.around(i: Ahead.Item, own: LatLon?) = Row.Builder().setTitle("Search around here").addText("A place by name, best pick first")
    .setImage(icon(R.drawable.ic_search), Row.IMAGE_TYPE_ICON).setBrowsable(true)
    .setOnClickListener { screenManager.push(NamedScreen(carContext, Ahead.Spot(i.km, i.stop?.town?.ifEmpty { null } ?: i.name, i.time, ""), own)) }.build()

/**
 * Finds a place by name around a stop or town. The keyboard only opens while parked, so what was searched for before
 * and a few common names can be tapped.
 */
class NamedScreen(ctx: CarContext, private val spot: Ahead.Spot, private val own: LatLon?) : Screen(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private var found: List<Search.Near>? = null
    private var loading = false
    private var note = ""

    override fun onGetTemplate(): Template {
        val t = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(s: String) = Unit
            override fun onSearchSubmitted(s: String) = search(s)
        }).setHeaderAction(Action.BACK).setSearchHint("Search around ${spot.name}").setShowKeyboardByDefault(false)
        if (loading) return t.setLoading(true).build()
        val list = ItemList.Builder().setNoItemsMessage(note)
        val l = found
        if (l == null) for (q in (TripEngine.hunts + COMMON).distinctBy { it.lowercase() }.take(6))
            list.addItem(Row.Builder().setTitle(q).setOnClickListener { search(q) }.build())
        else for ((i, n) in l.take(6).withIndex()) {
            val kind = Search.kindOf(n.place)
            list.addItem(Row.Builder().setTitle(n.place.name).addText((if (i == 0 && l.size > 1) "Best pick. " else "") + n.offText() + (if (n.place.detail.isEmpty()) "" else ". " + n.where()))
                .setImage(icon(kindIcon(kind)), Row.IMAGE_TYPE_ICON).setOnClickListener {
                    val old = TripEngine.addFound(n.place, kind, own)
                    CarToast.makeText(carContext, if (old == null) "Added ${n.place.name}" else "${n.place.name} instead of $old", CarToast.LENGTH_SHORT).show()
                    screenManager.popToRoot()
                }.build())
        }
        return t.setItemList(list.build()).build()
    }

    private fun search(q: String) {
        val r = TripEngine.trip?.route
        if (q.isBlank() || r == null || loading) return
        loading = true
        TripEngine.hunted(q)
        invalidate()
        Thread {
            val f = runCatching { Search.named(r, spot.km, q, TripEngine.kmNow, TripEngine.trip?.pois ?: emptyList()) }
            main.post {
                loading = false
                found = f.getOrDefault(emptyList())
                note = if (f.isSuccess) "No \"$q\" on the map around ${spot.name}" else "Search isn't answering. Check the signal."
                invalidate()
            }
        }.start()
    }

    companion object {
        val COMMON = listOf("Tim Hortons", "A&W", "McDonald's", "Subway", "Dairy Queen", "Costco")
    }
}

private fun navigate(c: CarContext, p: LatLon, name: String) {
    // Google Maps gives the directions from here.
    TripEngine.holdGuide()
    runCatching { c.startCarApp(DriveService.navIntent(p, name)) }.onFailure {
        CarToast.makeText(c, "Couldn't open navigation", CarToast.LENGTH_SHORT).show()
    }
}

/** One planned stop: go there, or push on without it. */
class StopScreen(ctx: CarContext, private val i: Ahead.Item) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        val s = i.stop
        if (s?.real == true) list.addItem(Row.Builder().setTitle("Guide me there").addText("Directions in this app")
            .setImage(icon(R.drawable.ic_route), Row.IMAGE_TYPE_ICON)
            .setOnClickListener {
                TripEngine.guideTo(s)
                screenManager.popToRoot()
            }.build())
        if (i.nav != null && s?.real == true) list.addItem(Row.Builder().setTitle("Navigate there in Google Maps")
            .setImage(icon(R.drawable.ic_nav), Row.IMAGE_TYPE_ICON)
            .setOnClickListener { navigate(carContext, i.nav, i.name) }.build())
        if (s != null) list.addItem(around(i, null))
        if (s != null) list.addItem(Row.Builder().setTitle("Skip this stop").addText(Ahead.skipText(s))
            .setOnClickListener {
                TripEngine.skip(s)
                CarToast.makeText(carContext, "Stop skipped", CarToast.LENGTH_SHORT).show()
                screenManager.popToRoot()
            }.build())
        return ListTemplate.Builder().setTitle(i.name).setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }
}

/** Destination search. Android Auto only offers the keyboard while parked; voice works any time. */
class FindScreen(ctx: CarContext) : Screen(ctx) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    /** Null until something was searched for: the saved trips show first. */
    private var results: List<Place>? = null
    private var loading = false
    private var note = "Say or type where you're going"

    override fun onGetTemplate(): Template {
        val t = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(s: String) = Unit
            override fun onSearchSubmitted(s: String) = search(s)
        }).setHeaderAction(Action.BACK).setSearchHint("Where to?").setShowKeyboardByDefault(false)
        if (loading) return t.setLoading(true).build()
        val list = ItemList.Builder().setNoItemsMessage(note)
        fun row(title: String, detail: String, go: () -> Unit) = list.addItem(Row.Builder().setTitle(title).apply { if (detail.isNotEmpty()) addText(detail) }
            .setOnClickListener {
                go()
                screenManager.popToRoot()
            }.build())
        val found = results
        if (found != null) for (p in found.take(6)) row(p.name, p.detail) { TripEngine.planTrip(p) }
        else for (s in TripEngine.saved.take(6)) row(s.title, s.detail) { TripEngine.openTrip(s) }
        return t.setItemList(list.build()).build()
    }

    private fun search(q: String) {
        if (q.isBlank()) return
        loading = true
        invalidate()
        io.execute {
            val r = runCatching { Search.find(q, TripEngine.here) }
            main.post {
                loading = false
                results = r.getOrDefault(emptyList())
                note = if (r.isSuccess) "Nothing found for \"$q\"" else "Search isn't answering. Check the signal."
                invalidate()
            }
        }
    }
}

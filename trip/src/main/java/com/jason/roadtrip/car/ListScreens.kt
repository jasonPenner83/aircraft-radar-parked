package com.jason.roadtrip.car

import android.os.Handler
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import com.jason.roadtrip.Ahead
import com.jason.roadtrip.DriveService
import com.jason.roadtrip.R
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.net.Search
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
                    Ahead.Kind.STOP -> R.drawable.ic_pin
                    Ahead.Kind.NIGHT -> R.drawable.ic_bed
                    Ahead.Kind.ARRIVE -> R.drawable.ic_flag
                    else -> R.drawable.ic_cloud
                }), Row.IMAGE_TYPE_ICON)
            if (i.stop != null) row.setBrowsable(true).setOnClickListener { screenManager.push(StopScreen(carContext, i)) }
            else if (i.nav != null) row.setOnClickListener { navigate(carContext, i.nav, i.name) }
            list.addItem(row.build())
        }
        return ListTemplate.Builder().setTitle("Ahead").setHeaderAction(Action.BACK)
            .setSingleList(list.build()).build()
    }

}

private fun navigate(c: CarContext, p: LatLon, name: String) {
    runCatching { c.startCarApp(DriveService.navIntent(p, name)) }.onFailure {
        CarToast.makeText(c, "Couldn't open navigation", CarToast.LENGTH_SHORT).show()
    }
}

/** One planned stop: go there, or push on without it. */
class StopScreen(ctx: CarContext, private val i: Ahead.Item) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        val s = i.stop
        if (i.nav != null && s?.real == true) list.addItem(Row.Builder().setTitle("Navigate there")
            .setImage(icon(R.drawable.ic_nav), Row.IMAGE_TYPE_ICON)
            .setOnClickListener { navigate(carContext, i.nav, i.name) }.build())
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
    private var results: List<Place> = TripEngine.recents
    private var loading = false
    private var note = "Say or type where you're going"

    override fun onGetTemplate(): Template {
        val t = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(s: String) = Unit
            override fun onSearchSubmitted(s: String) = search(s)
        }).setHeaderAction(Action.BACK).setSearchHint("Where to?").setShowKeyboardByDefault(false)
        if (loading) return t.setLoading(true).build()
        val list = ItemList.Builder().setNoItemsMessage(note)
        for (p in results.take(6)) {
            list.addItem(Row.Builder().setTitle(p.name).apply { if (p.detail.isNotEmpty()) addText(p.detail) }
                .setOnClickListener {
                    TripEngine.planTrip(p)
                    screenManager.popToRoot()
                }.build())
        }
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

package com.jason.roadtrip.car

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.jason.roadtrip.Ahead
import com.jason.roadtrip.DriveService
import com.jason.roadtrip.Fuel
import com.jason.roadtrip.Hunt
import com.jason.roadtrip.R
import com.jason.roadtrip.Saved
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.Whereabouts
import com.jason.roadtrip.core.Stop
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.render.CarLayout
import com.jason.roadtrip.render.Panel
import com.jason.roadtrip.render.TileStore
import com.jason.roadtrip.render.TripRenderer

internal fun Screen.icon(id: Int): CarIcon = CarIcon.Builder(IconCompat.createWithResource(carContext, id)).build()

/** The main car screen. The app draws everything itself; Android Auto adds the buttons. */
class MapScreen(ctx: CarContext) : Screen(ctx), SurfaceCallback, DefaultLifecycleObserver {
    private val main = Handler(Looper.getMainLooper())
    private val tiles = TileStore(ctx) { redrawSoon() }
    private val ren = TripRenderer(tiles)
    private val layout = CarLayout(ren)
    private var box: SurfaceContainer? = null
    private var stable: Rect? = null
    private var visible: Rect? = null
    /** Where things were last drawn. */
    private var area = Rect()
    private var queued = false
    private var buttons = ""
    /** The trip last looked at here, so another one opens with its summary. */
    private var seen: Long? = null
    private var moving = TripEngine.driving
    private val changed = {
        greet()
        redrawSoon()
        // Ask for a new template only when the buttons change.
        if (buttons != buttonKey()) invalidate()
    }

    private fun buttonKey() = "${TripEngine.trip != null} ${TripEngine.driving} ${TripEngine.guide} ${TripEngine.held} ${layout.side} ${TripEngine.trackUp} ${TripEngine.look} ${TripEngine.canStart()} ${TripEngine.opening != null}"

    init {
        lifecycle.addObserver(this)
        ctx.getCarService(AppManager::class.java).setSurfaceCallback(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        TripEngine.listen(changed)
        TripEngine.acquireGps()
        TripEngine.onAsk = ::ask
        greet()
        if (TripEngine.driving && !DriveService.running) DriveService.start(carContext)
        redrawSoon()
    }

    override fun onStop(owner: LifecycleOwner) {
        TripEngine.unlisten(changed)
        TripEngine.releaseGps()
        TripEngine.onAsk = null
    }

    override fun onDestroy(owner: LifecycleOwner) = tiles.close()

    override fun onGetTemplate(): Template {
        val has = TripEngine.trip != null
        buttons = buttonKey()
        val strip = ActionStrip.Builder()
        if (layout.side == CarLayout.Side.START && has && TripEngine.opening == null && (TripEngine.driving || TripEngine.canStart())) {
            strip.addAction(if (TripEngine.driving) button().setTitle("End drive").setOnClickListener {
                TripEngine.endDrive()
                open(null)
            }.build() else start())
            strip.addAction(button().setIcon(icon(R.drawable.ic_close)).setOnClickListener { open(null) }.build())
            return NavigationTemplate.Builder().setActionStrip(strip.build()).setMapActionStrip(ActionStrip.Builder().addAction(Action.PAN).build()).build()
        }
        // An open list has one button: the one that puts it away. The hand stays, or taps and drags don't reach the app.
        if (layout.side != null) return NavigationTemplate.Builder()
            .setActionStrip(strip.addAction(button().setTitle("Close").setOnClickListener { open(null) }.build()).build())
            .setMapActionStrip(ActionStrip.Builder().addAction(Action.PAN).build()).build()
        if (has) {
            // Only one button may have a word on it.
            val ready = TripEngine.canStart()
            if (ready) strip.addAction(start())
            strip.addAction(side(CarLayout.Side.STOPS, R.drawable.ic_flag, if (ready) null else "Stops"))
            if (TripEngine.driving) strip.addAction(side(CarLayout.Side.REST, R.drawable.ic_cup))
            strip.addAction(side(CarLayout.Side.WEATHER, R.drawable.ic_cloud))
        } else strip.addAction(button().setIcon(icon(R.drawable.ic_search)).setOnClickListener { screenManager.push(FindScreen(carContext)) }.build())
        // Four buttons at most, so everything else is behind this one.
        strip.addAction(button().setIcon(icon(R.drawable.ic_menu))
            .setOnClickListener { screenManager.push(MoreScreen(carContext, ::open)) }.build())

        val map = ActionStrip.Builder()
            .addAction(button().setIcon(icon(R.drawable.ic_plus)).setOnClickListener { zoom(1.0) }.build())
            .addAction(button().setIcon(icon(R.drawable.ic_minus)).setOnClickListener { zoom(-1.0) }.build())
            .addAction(compass())
            .addAction(Action.PAN)
        return NavigationTemplate.Builder().setActionStrip(strip.build()).setMapActionStrip(map.build()).build()
    }

    /** Buttons fade out after a few seconds unless they're marked to stay. */
    private fun button() = Action.Builder().apply { if (runCatching { carContext.carAppApiLevel >= 5 }.getOrDefault(false)) setFlags(Action.FLAG_IS_PERSISTENT) }

    private fun start() = button().setTitle(if (TripEngine.paused) "Continue" else "Start").setOnClickListener {
        TripEngine.startDrive()
        DriveService.start(carContext)
        open(null)
    }.build()

    /** Shows the summary of a trip that wasn't here before, or the list when it's finished. Once the drive is on, the summary goes. */
    private fun greet() {
        val e = TripEngine
        val began = e.driving && !moving
        moving = e.driving
        if (began && layout.side == CarLayout.Side.START) open(null)
        val id = e.trip?.id
        if (id == seen) return
        seen = id
        if (id != null && !e.driving && layout.side == null) open(if (e.canStart()) CarLayout.Side.START else CarLayout.Side.TRIPS)
    }

    /** A button that opens a list. */
    private fun side(s: CarLayout.Side, image: Int, title: String? = null) = button().setIcon(icon(image))
        .apply { if (title != null) setTitle(title) }.setOnClickListener { open(s) }.build()

    /** Opens a list over the map, or closes the open one. */
    internal fun open(s: CarLayout.Side?) {
        main.removeCallbacks(giveUp)
        // The summary goes with a look at the whole route.
        if (s == CarLayout.Side.START) {
            layout.overview = true
            layout.free = false
        } else if (layout.side == CarLayout.Side.START) layout.overview = false
        layout.side = s
        redrawSoon()
        invalidate()
    }

    /** Nobody answered whether it's time for a rest. It asks again later. */
    private val giveUp = Runnable { if (layout.asked) open(null) }

    /** Swaps north up and track up. The picture is the one in use. From the whole route it goes back to the truck. */
    private fun compass() = button().setIcon(icon(if (TripEngine.trackUp) R.drawable.ic_nav else R.drawable.ic_north)).setOnClickListener {
        if (layout.overview) layout.overview = false else TripEngine.turnMap(!TripEngine.trackUp)
        layout.free = false
        toast(if (TripEngine.trackUp) "Track up" else "North up")
        redrawSoon()
        invalidate()
    }.build()

    private fun swapBar() {
        TripEngine.swapBar()
        toast(if (TripEngine.barNext) "Showing the next stop" else "Showing the end of the day's drive")
    }

    /** Asks whether it's time for a rest, with the next places to stop. */
    private fun ask(a: com.jason.roadtrip.Alert) {
        open(CarLayout.Side.REST)
        layout.asked = true
        main.postDelayed(giveUp, 60_000)
    }

    /** What a tap on the open list does. */
    private fun chose(what: Any) {
        val from = layout.side
        when (what) {
            Panel.Tap.MORE -> layout.turn(1, true)
            Panel.Tap.AGAIN -> Hunt.again(TripEngine)
            Panel.Tap.BUTTON -> when (from) {
                CarLayout.Side.FIND -> {
                    Hunt.next(TripEngine)
                    layout.page = 0
                }
                CarLayout.Side.START -> if (TripEngine.driving) wholeRoute() else open(CarLayout.Side.TRIPS)
                CarLayout.Side.WEATHER -> screenManager.push(AheadScreen(carContext))
                CarLayout.Side.FUEL -> {
                    TripEngine.filledUp()
                    toast("Tank set to full")
                    open(null)
                }
                else -> {
                    toast("I'll ask again in ${TripEngine.hm(TripEngine.settings.askAgainMin * 60.0)}")
                    open(null)
                }
            }
            is Stop -> Ahead.all(TripEngine).firstOrNull { it.nav?.lat == what.lat && it.nav.lon == what.lon && (it.stop != null || it.own != null) }
                ?.let { screenManager.push(if (it.stop != null) StopScreen(carContext, it) else OwnScreen(carContext, it)) }
            is Saved -> {
                TripEngine.openTrip(what)
                open(CarLayout.Side.START)
            }
            is Place -> {
                toast(TripEngine.restSoon(what))
                open(null)
            }
            is Hunt.Hit -> {
                Hunt.take(TripEngine, what)
                toast("Added ${what.title()}")
                open(null)
            }
            is Fuel.Station -> {
                TripEngine.addStop(what.place, StopKind.FUEL)
                toast("Fuel at ${what.place.name}, ${Math.round(what.km - TripEngine.kmNow)} km ahead")
                open(null)
            }
        }
        redrawSoon()
    }

    /** The whole route with every stop on it. */
    private fun wholeRoute() {
        layout.overview = true
        layout.side = null
        layout.free = false
        redrawSoon()
        invalidate()
    }

    private fun toast(s: String) = CarToast.makeText(carContext, s, CarToast.LENGTH_SHORT).show()

    private fun zoom(d: Double) {
        layout.free = true
        ren.cam.zoom = (ren.cam.zoom + d).coerceIn(3.0, 16.0)
        redrawSoon()
    }

    // ---- surface ----

    override fun onSurfaceAvailable(c: SurfaceContainer) {
        box = c
        redrawSoon()
    }

    override fun onSurfaceDestroyed(c: SurfaceContainer) {
        box = null
    }

    override fun onVisibleAreaChanged(a: Rect) {
        visible = Rect(a)
        redrawSoon()
    }

    override fun onStableAreaChanged(a: Rect) {
        stable = Rect(a)
        redrawSoon()
    }

    override fun onClick(x: Float, y: Float) {
        val what = layout.tapped(x, y)
        if (what != null) return chose(what)
        if (layout.covered(x, y)) return
        if (layout.pill?.contains(x, y) == true) open(CarLayout.Side.FUEL)
        else if (TripEngine.driving && layout.bar?.contains(x, y) == true) swapBar()
    }

    /** The drag on an open list so far, and when it last moved. */
    private var dragged = 0f
    private var draggedAt = 0L

    override fun onScroll(dx: Float, dy: Float) {
        if (layout.listed) {
            // A drag turns one page, however long it is. The map stays put meanwhile.
            val now = android.os.SystemClock.uptimeMillis()
            if (now - draggedAt > 300) dragged = 0f
            draggedAt = now
            val far = (box?.height ?: 400) / 12f
            val was = dragged
            dragged += dy
            if (Math.abs(was) < far && Math.abs(dragged) >= far) {
                layout.turn(if (dragged > 0) 1 else -1, false)
                dragged = Float.MAX_VALUE
                redrawSoon()
            }
            return
        }
        layout.free = true
        val k = ren.cam.size(ren.tileSize())
        val a = Math.toRadians(-ren.cam.turn.toDouble())
        ren.cam.x += (dx * Math.cos(a) - dy * Math.sin(a)) / k
        ren.cam.y = (ren.cam.y + (dx * Math.sin(a) + dy * Math.cos(a)) / k).coerceIn(0.0, 1.0)
        redrawSoon()
    }

    override fun onScale(fx: Float, fy: Float, f: Float) {
        if (f > 0) zoom(Math.log(f.toDouble()) / Math.log(2.0))
    }

    fun redrawSoon() {
        if (queued) return
        queued = true
        main.postDelayed({
            queued = false
            draw()
        }, 60)
    }

    private fun draw() {
        val b = box ?: return
        val s = b.surface ?: return
        if (!s.isValid || b.width <= 0 || b.height <= 0) return
        val c = runCatching { s.lockHardwareCanvas() }.getOrNull() ?: return
        try {
            if (layout.side == CarLayout.Side.INFO) Whereabouts.look(TripEngine)
            if (layout.side == CarLayout.Side.FUEL) Fuel.look(TripEngine)
            layout.theme = TripEngine.theme
            layout.light = TripEngine.look == TripEngine.Look.LIGHT || (TripEngine.look == TripEngine.Look.AUTO && !carContext.isDarkMode)
            layout.buttonsUp = (visible?.top ?: 0) > b.height * .08
            // With a list open there are fewer buttons, which may free up room. The rest of the screen stays put all the same.
            val room = safeArea(b.width, b.height, stable, visible)
            if (layout.side == null || !room.contains(area)) area = room
            layout.draw(c, b.width, b.height, area, TripEngine)
        } finally {
            runCatching { s.unlockCanvasAndPost(c) }
        }
        if (layout.turning) redrawSoon()
    }

    companion object {
        /**
         * Where the panels go. The stable area is clear of Android Auto's buttons even when they show,
         * so nothing jumps as they come and go. With the media card up, the map keeps its full size underneath and
         * only these areas get narrower, so both count. Falls back when a head unit reports something unusable.
         */
        fun safeArea(w: Int, h: Int, stable: Rect?, visible: Rect?): Rect {
            fun ok(a: Rect?) = a != null && a.width() >= w * .4 && a.height() >= h * .6
            val both = if (ok(stable) && ok(visible)) Rect(stable).takeIf { it.intersect(visible!!) } else null
            for (a in listOf(both, stable, visible)) if (ok(a)) return Rect(a)
            return Rect(0, (h * .17).toInt(), (w * .91).toInt(), h)
        }
    }
}

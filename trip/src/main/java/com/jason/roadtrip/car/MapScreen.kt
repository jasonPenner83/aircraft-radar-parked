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
import com.jason.roadtrip.DriveService
import com.jason.roadtrip.Guide
import com.jason.roadtrip.R
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.render.CarLayout
import com.jason.roadtrip.render.Theme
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
    private var queued = false
    private var buttons = ""
    private val changed = {
        redrawSoon()
        // Ask for a new template only when the buttons change.
        if (buttons != buttonKey()) invalidate()
    }

    private fun buttonKey() = "${TripEngine.trip != null} ${TripEngine.driving} ${TripEngine.guide} ${TripEngine.held} ${layout.details} ${layout.side} ${TripEngine.trackUp} ${TripEngine.look}"

    init {
        lifecycle.addObserver(this)
        ctx.getCarService(AppManager::class.java).setSurfaceCallback(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        TripEngine.listen(changed)
        TripEngine.acquireGps()
        if (TripEngine.driving && !DriveService.running) DriveService.start(carContext)
        redrawSoon()
    }

    override fun onStop(owner: LifecycleOwner) {
        TripEngine.unlisten(changed)
        TripEngine.releaseGps()
    }

    override fun onDestroy(owner: LifecycleOwner) = tiles.close()

    override fun onGetTemplate(): Template {
        val has = TripEngine.trip != null
        buttons = buttonKey()
        val strip = ActionStrip.Builder()
        if (has) {
            val ahead = button().setIcon(icon(R.drawable.ic_list)).setOnClickListener { screenManager.push(AheadScreen(carContext)) }
            if (layout.details) strip.addAction(ahead.setTitle("Ahead").build())
            else {
                strip.addAction(side(CarLayout.Side.STOPS, R.drawable.ic_flag, if (layout.side == null) "Stops" else null))
                // With the stops showing, this is where to change them.
                if (layout.side == CarLayout.Side.STOPS) strip.addAction(ahead.build())
                if (layout.side == CarLayout.Side.WEATHER) strip.addAction(details(R.drawable.ic_pace))
            }
            val talking = TripEngine.guide == Guide.VOICE && !TripEngine.held
            if (TripEngine.driving && !layout.details && layout.side == null) strip.addAction(button().setIcon(icon(if (talking) R.drawable.ic_voice else R.drawable.ic_mute)).setOnClickListener {
                TripEngine.setGuide(if (talking) Guide.SILENT else Guide.VOICE)
                toast(if (talking) "Directions are silent" else "Directions are spoken")
            }.build())
            if (layout.details) strip.addAction(button().setIcon(icon(R.drawable.ic_fuel)).setOnClickListener {
                TripEngine.filledUp()
                toast("Tank set to full")
            }.build())
            if (layout.details) strip.addAction(details(R.drawable.ic_nav))
            else strip.addAction(side(CarLayout.Side.WEATHER, R.drawable.ic_cloud, null))
        }
        // Four buttons at most. Before leaving, the weather view can switch between now and on arrival.
        if (has && layout.details && !TripEngine.driving) strip.addAction(button().setIcon(icon(R.drawable.ic_cloud))
            .setOnClickListener { toggleWeather(carContext) }.build())
        else if (has && TripEngine.driving && layout.side == CarLayout.Side.STOPS) strip.addAction(wholeRoute())
        else if (has && !layout.details && layout.side == CarLayout.Side.WEATHER) strip.addAction(colours())
        else strip.addAction(button().setIcon(icon(R.drawable.ic_search))
            .setOnClickListener { screenManager.push(if (TripEngine.trip != null) MenuScreen(carContext) else FindScreen(carContext)) }.build())

        val map = ActionStrip.Builder()
            .addAction(button().setIcon(icon(R.drawable.ic_plus)).setOnClickListener { zoom(1.0) }.build())
            .addAction(button().setIcon(icon(R.drawable.ic_minus)).setOnClickListener { zoom(-1.0) }.build())
            .addAction(if (layout.details) swapView() else compass())
            .addAction(Action.PAN)
        return NavigationTemplate.Builder().setActionStrip(strip.build()).setMapActionStrip(map.build()).build()
    }

    /** Buttons fade out after a few seconds unless they're marked to stay. */
    private fun button() = Action.Builder().apply { if (runCatching { carContext.carAppApiLevel >= 5 }.getOrDefault(false)) setFlags(Action.FLAG_IS_PERSISTENT) }

    /** A button that opens a list beside the turn, or puts it away. Only one button may have a word on it. */
    private fun side(s: CarLayout.Side, image: Int, title: String?) = button().setIcon(icon(image)).apply {
        if (layout.side == s) setTitle("Hide") else if (title != null) setTitle(title)
    }.setOnClickListener {
        layout.side = if (layout.side == s) null else s
        redrawSoon()
        invalidate()
    }.build()

    /** The weather timeline with the pace panel, or back to the map. */
    private fun details(image: Int) = button().setIcon(icon(image)).setOnClickListener {
        layout.details = !layout.details
        layout.free = false
        redrawSoon()
        invalidate()
    }.build()

    /** Swaps north up and track up. The picture is the one in use. From the whole route it goes back to the truck. */
    private fun compass() = button().setIcon(icon(if (TripEngine.trackUp) R.drawable.ic_nav else R.drawable.ic_north)).setOnClickListener {
        if (layout.overview) layout.overview = false else TripEngine.turnMap(!TripEngine.trackUp)
        layout.free = false
        toast(if (TripEngine.trackUp) "Track up" else "North up")
        redrawSoon()
        invalidate()
    }.build()

    /** Auto, light, dark, and round again. The picture is the one in use. */
    private fun colours() = button().setIcon(icon(when (TripEngine.look) {
        TripEngine.Look.AUTO -> R.drawable.ic_auto
        TripEngine.Look.LIGHT -> R.drawable.ic_light
        TripEngine.Look.DARK -> R.drawable.ic_dark
    })).setOnClickListener {
        if (TripEngine.theme != Theme.STANDARD) {
            toast("${TripEngine.theme.label} is always dark")
            return@setOnClickListener
        }
        TripEngine.nextLook()
        toast(when (TripEngine.look) {
            TripEngine.Look.AUTO -> "Light by day, dark by night"
            TripEngine.Look.LIGHT -> "Always light"
            TripEngine.Look.DARK -> "Always dark"
        })
    }.build()

    /** The whole route with every stop on it. */
    private fun wholeRoute() = button().setIcon(icon(R.drawable.ic_route)).setOnClickListener {
        layout.overview = true
        layout.side = null
        layout.free = false
        toast("Whole route")
        redrawSoon()
        invalidate()
    }.build()

    /** In the detailed view: from a moved map back to the route, and after that, closer or wider. */
    private fun swapView() = button().setIcon(icon(R.drawable.ic_route)).setOnClickListener {
        if (TripEngine.closeUp()) layout.wide = !layout.wide && !layout.free
        else if (layout.free) layout.follow = false else layout.follow = !layout.follow
        layout.free = false
        redrawSoon()
    }.build()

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

    override fun onScroll(dx: Float, dy: Float) {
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
            layout.theme = TripEngine.theme
            layout.light = TripEngine.look == TripEngine.Look.LIGHT || (TripEngine.look == TripEngine.Look.AUTO && !carContext.isDarkMode)
            layout.buttonsUp = (visible?.top ?: 0) > b.height * .08
            layout.draw(c, b.width, b.height, safeArea(b.width, b.height, stable, visible), TripEngine)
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

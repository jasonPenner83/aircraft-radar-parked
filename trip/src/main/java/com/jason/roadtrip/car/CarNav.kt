package com.jason.roadtrip.car

import androidx.car.app.CarContext
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.jason.roadtrip.TripEngine
import com.jason.roadtrip.core.Move
import com.jason.roadtrip.core.Zones
import java.util.TimeZone

/**
 * Tells Android Auto that this app is giving directions, so only one app guides at a time, and passes
 * on the next turn for a dash that shows it. When another app (Google Maps) starts guiding, ours goes quiet.
 */
class CarNav(ctx: CarContext) : DefaultLifecycleObserver {
    private val nav = ctx.getCarService(NavigationManager::class.java)
    private var on = false
    private var sentAt = 0L
    private val changed = { update() }

    init {
        nav.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() {
                on = false
                TripEngine.holdGuide()
            }
        })
    }

    override fun onCreate(owner: LifecycleOwner) {
        TripEngine.listen(changed)
        update()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        TripEngine.unlisten(changed)
        if (on) runCatching { nav.navigationEnded() }
        on = false
        runCatching { nav.clearNavigationManagerCallback() }
    }

    private fun update() {
        val want = TripEngine.guiding
        if (want != on) {
            on = want
            runCatching { if (want) nav.navigationStarted() else nav.navigationEnded() }
        }
        if (on && System.currentTimeMillis() - sentAt > 2000) {
            sentAt = System.currentTimeMillis()
            runCatching { trip()?.let { nav.updateTrip(it) } }
        }
    }

    companion object {
        /** The next turn (or a [Cluster.line] in its place) and the destination, in the library's own terms. */
        fun trip(): Trip? {
            val e = TripEngine
            val t = e.trip ?: return null
            val p = e.plan ?: return null
            fun estimate(km: Double, sec: Double, at: Long, there: Double) = TravelEstimate.Builder(
                if (km >= 1) Distance.create(km, Distance.UNIT_KILOMETERS_P1) else Distance.create(km * 1000, Distance.UNIT_METERS),
                DateTimeWithZone.create(at * 1000, t.offsetAt(there, at), t.zoneAt(there)?.let { Zones.short(it, at) }?.ifEmpty { null } ?: TimeZone.getDefault().id),
            ).setRemainingTimeSeconds(sec.toLong().coerceAtLeast(0)).build()
            val b = Trip.Builder()
            val extra = Cluster.line(e)
            if (extra != null) {
                val sec = e.untilTurn(extra.km)
                b.addStep(Step.Builder(extra.text).setRoad(extra.text).setManeuver(Maneuver.Builder(Maneuver.TYPE_STRAIGHT).build()).build(),
                    estimate((extra.km - e.kmNow).coerceAtLeast(0.0), sec, e.now() + sec.toLong(), extra.km))
            } else e.nextTurn()?.let { n ->
                val sec = e.untilTurn(n.km)
                val step = Step.Builder(n.text).setManeuver(Maneuver.Builder(type(n.move)).build())
                if (n.road.isNotEmpty()) step.setRoad(n.road)
                b.addStep(step.build(), estimate((n.km - e.kmNow).coerceAtLeast(0.0), sec, e.now() + sec.toLong(), n.km))
            }
            val end = e.etaOf(t.route.totalKm, p.arrival)
            return b.addDestination(Destination.Builder().setName(t.dest.name).build(),
                estimate((t.route.totalKm - e.kmNow).coerceAtLeast(0.0), (end - e.now()).toDouble(), end, t.route.totalKm)).build()
        }

        private fun type(m: Move) = when (m) {
            Move.STRAIGHT, Move.STOP -> Maneuver.TYPE_STRAIGHT
            Move.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
            Move.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
            Move.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
            Move.UTURN -> Maneuver.TYPE_U_TURN_LEFT
            Move.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
            Move.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
            Move.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
            Move.RAMP_RIGHT -> Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT
            Move.RAMP_LEFT -> Maneuver.TYPE_OFF_RAMP_SLIGHT_LEFT
            Move.MERGE -> Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
            Move.ROUNDABOUT -> Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
            Move.FERRY -> Maneuver.TYPE_FERRY_BOAT
            Move.ARRIVE -> Maneuver.TYPE_DESTINATION
        }
    }
}

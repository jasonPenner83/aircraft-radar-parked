package com.jason.roadtrip

import android.location.Location
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.net.Router
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** One real route from the real service. Only runs with LIVE=1, because it's a shared free server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FerroLiveTest {
    @Test fun aRealRouteWithAStop() {
        assumeTrue(System.getenv("LIVE") == "1")
        TripEngine.init(RuntimeEnvironment.getApplication())
        val pts = listOf(LatLon(49.8951, -97.1384), LatLon(49.8469, -99.9531), LatLon(50.4452, -104.6189))
        val r = Ferro.route(pts, Double.NaN)
        println("LIVE ${r.totalKm.toInt()} km ${TripEngine.hm(r.totalSec)}, ${r.turns.size} turns, limits on ${r.limit.count { !it.isNaN() }} of ${r.pts.size}, raw ${r.raw?.length}")
        assertNotNull("the answer Ferrostar needs", r.raw)
        Thread.sleep(1500)
        val own = Router.route(pts)
        println("LIVE Road Trip's own: ${own.totalKm.toInt()} km ${TripEngine.hm(own.totalSec)}, ${own.turns.size} turns")
        assertEquals(own.totalKm, r.totalKm, own.totalKm * .02)
        assertEquals(own.totalSec, r.totalSec, own.totalSec * .05)
        assertEquals(own.turns.map { it.text }, r.turns.map { it.text })
        TripEngine.setForTest(Trip(Place("Regina", "", 50.4452, -104.6189), 0, r), Settings(), 100.0, 0.0, true, pts[0], 50.0)
        val f = Ferro.follow(r, Location("gps").apply { latitude = r.pts[0].lat; longitude = r.pts[0].lon }, 0.0)
        println("LIVE first words: ${f?.say}")
        assertNotNull(f?.say)
    }
}

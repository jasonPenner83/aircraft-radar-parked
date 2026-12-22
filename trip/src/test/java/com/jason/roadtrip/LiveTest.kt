package com.jason.roadtrip

import android.graphics.Bitmap
import android.graphics.Canvas
import com.jason.roadtrip.car.MapScreen
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Planner
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.net.Along
import com.jason.roadtrip.net.Forecast
import com.jason.roadtrip.net.Router
import com.jason.roadtrip.net.Search
import com.jason.roadtrip.render.CarLayout
import com.jason.roadtrip.render.TileStore
import com.jason.roadtrip.render.TripRenderer
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Plans one real trip against the real services and draws it. Only runs with LIVE=1, because these
 * are shared free servers: Actions runs it once per push, never on pull requests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun winnipegToCalgary() {
        assumeTrue(System.getenv("LIVE") == "1")
        val wpg = LatLon(49.8951, -97.1384)
        val dest = Search.find("Calgary", wpg).also { l -> println("SEARCH ${l.take(3)}") }.first()
        var t0 = System.currentTimeMillis()
        fun lap(s: String) { println("LIVE $s ${System.currentTimeMillis() - t0} ms"); t0 = System.currentTimeMillis() }
        val r = Router.route(listOf(wpg, LatLon(dest.lat, dest.lon))); lap("route ${r.totalKm.toInt()} km ${TripEngine.hm(r.totalSec)} ${r.pts.size} pts")
        org.robolectric.shadows.ShadowLog.stream = System.out
        // Through Yorkton and Saskatoon on the Yellowhead, as if dragged there in Google Maps.
        val north = listOf(LatLon(51.2139, -102.4628), LatLon(52.1332, -106.6700))
        val yh = Router.route(listOf(wpg) + north + LatLon(dest.lat, dest.lon)); lap("via north ${yh.totalKm.toInt()} km ${TripEngine.hm(yh.totalSec)}")
        north.forEach { p -> assertTrue("missed $p", yh.snap(p).offKm < .3) }
        assertTrue(yh.totalKm in r.totalKm + 20..r.totalKm + 400)
        val raw = Along.load(r); raw.forEach { println("RAW ${it.length} ${it.take(160).replace('\n', ' ')}") }; lap("overpass ${raw.sumOf { it.length }} bytes in ${raw.size}")
        val f = Along.parse(raw, r); lap("parsed ${f.pois.count { it.fuel }} stations, ${f.pois.count { !it.fuel }} rest areas, ${f.towns.size} towns")
        val n = Router.loadLimits(r); lap("limits on $n of ${r.pts.size} points: ${r.limit.filter { !it.isNaN() }.groupingBy { it }.eachCount()}")
        println("LIMITED KM ${(0 until r.pts.size - 1).filter { !r.limit[it].isNaN() }.sumOf { r.cumKm[it + 1] - r.cumKm[it] }.toInt()}")
        val now = System.currentTimeMillis() / 1000
        val kms = (0..24).map { r.totalKm * it / 24 }
        val wx = Forecast.parse(Forecast.load(r, kms, 4), kms, kms.mapIndexed { i, k -> if (i == 24) dest.name else Planner.townNear(f.towns, k).ifEmpty { "km ${k.toInt()}" } })
        lap("weather ${wx.size} points")
        TripEngine.init(app)
        val t = Trip(dest, now, r, f.pois, f.towns, wx, now)
        TripEngine.setForTest(t, Settings(), 80.0, 0.0, false, wpg, Double.NaN)
        println("WARNINGS ${TripEngine.plan!!.warnings}")
        Ahead.forPhone(TripEngine).forEach { println("PHONE ${it.title} | ${it.detail}") }
        for ((name, km, kmh) in listOf(Triple("live-start", 0.0, Double.NaN), Triple("live-highway", 150.0, 118.0))) {
            TripEngine.setForTest(t, Settings(), 70.0, km, true, r.pointAt(km), kmh)
            draw(name)
        }
        assertTrue(f.pois.any { it.fuel })
        assertTrue(n > r.pts.size / 3)
        assertTrue(wx.all { it.at(now) != null })
    }

    private fun draw(name: String) {
        val b = Bitmap.createBitmap(800, 415, Bitmap.Config.ARGB_8888)
        val lay = CarLayout(TripRenderer(TileStore(app) {}))
        val safe = MapScreen.safeArea(800, 415, null, null)
        repeat(12) {
            lay.draw(Canvas(b), 800, 415, safe, TripEngine)
            Thread.sleep(700)
        }
        val f = File("build/shots/$name.png")
        f.parentFile!!.mkdirs()
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

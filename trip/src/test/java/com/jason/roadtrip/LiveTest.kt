package com.jason.roadtrip

import android.graphics.Bitmap
import android.graphics.Canvas
import com.jason.roadtrip.car.MapScreen
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Planner
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.net.Along
import com.jason.roadtrip.net.Forecast
import com.jason.roadtrip.net.Roads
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

    @Test fun acrossThePrairiesWithANight() {
        assumeTrue(System.getenv("LIVE") == "1")
        val wpg = LatLon(49.8951, -97.1384)
        val dest = Search.find("Edmonton", wpg).also { l -> println("SEARCH ${l.take(3)}") }.first()
        val bed = Search.find("Saskatoon", wpg).first()
        var t0 = System.currentTimeMillis()
        fun lap(s: String) { println("LIVE $s ${System.currentTimeMillis() - t0} ms"); t0 = System.currentTimeMillis() }
        val r = Router.route(listOf(wpg, LatLon(bed.lat, bed.lon), LatLon(dest.lat, dest.lon))); lap("route ${r.totalKm.toInt()} km ${TripEngine.hm(r.totalSec)} ${r.pts.size} pts")
        println("LIVE ${r.turns.size} turns"); r.turns.take(12).forEach { println("LIVE turn ${it.km} ${it.move} | ${it.text} | ${it.say}") }
        for (k in listOf(StopKind.FAST_FOOD, StopKind.RESTAURANT, StopKind.NIGHT, StopKind.BREAK))
            println("LIVE near Yorkton and Saskatoon $k " + Search.near(r, listOf(r.snap(LatLon(51.21, -102.46)).km, r.snap(LatLon(bed.lat, bed.lon)).km), k).map { "${it.place.name} ${it.offText()}" })
        for (v in Roads.along(r) + Roads.PROVINCES.last()) runCatching {
            val on = if (v.name == "Ontario") Router.route(listOf(LatLon(49.77, -94.49), LatLon(48.38, -89.25))) else r
            val raw = Roads.fetch(v, on)
            for (b in raw) {
                val fs = org.json.JSONObject(b).getJSONArray("features")
                val ps = (0 until fs.length()).map { fs.getJSONObject(it).getJSONObject("properties") }
                println("LIVE roads ${v.name}: ${ps.size}, ${ps.groupingBy { it.optString("Primary_Condition").ifEmpty { it.optString("EventType") + "/" + it.optString("EventSubType") } }.eachCount()}")
                ps.take(2).forEach { println("LIVE raw $it".take(700)) }
            }
            println("LIVE roads ${v.name} used:"); Roads.merge(Roads.parse(raw, on, System.currentTimeMillis() / 1000)).forEach { println("LIVE road $it") }
        }.onFailure { println("LIVE roads ${v.name} failed $it") }
        for (u in listOf("winterroads", "event", "alerts")) println("LIVE direct $u " + runCatching { com.jason.roadtrip.net.Http.get("https://hotline.gov.sk.ca/api/v2/get/$u?format=json") }
            .fold({ "${it.length} ${it.take(1500)}" }, { "failed $it ${(it as? com.jason.roadtrip.net.Http.Status)?.body?.take(200)}" }))
        val report = Roads.load(r, System.currentTimeMillis() / 1000)
        lap("roads: ${report?.summary(0.0, r.totalKm)}, missing ${report?.missing}")
        org.robolectric.shadows.ShadowLog.stream = System.out
        val mid = r.snap(LatLon(bed.lat, bed.lon))
        assertTrue("missed ${bed.name}", mid.offKm < .5)
        println("LIVE night at km ${mid.km.toInt()}, ${TripEngine.hm(r.secAt(mid.km))} in")
        val raw = Along.load(r); raw.forEach { println("RAW ${it.length} ${it.take(160).replace('\n', ' ')}") }; lap("overpass ${raw.sumOf { it.length }} bytes in ${raw.size}")
        val f = Along.parse(raw, r); lap("parsed ${f.pois.count { it.fuel }} stations, ${f.pois.count { !it.fuel }} rest areas, ${f.towns.size} towns")
        val n = Router.loadLimits(r); lap("limits on $n of ${r.pts.size} points: ${r.limit.filter { !it.isNaN() }.groupingBy { it }.eachCount()}")
        println("LIMITED KM ${(0 until r.pts.size - 1).filter { !r.limit[it].isNaN() }.sumOf { r.cumKm[it + 1] - r.cumKm[it] }.toInt()}")
        val now = System.currentTimeMillis() / 1000
        val kms = (0..24).map { r.totalKm * it / 24 }
        val wx = Forecast.parse(Forecast.load(r, kms, 10), kms, kms.mapIndexed { i, k -> if (i == 24) dest.name else Planner.townNear(f.towns, k).ifEmpty { "km ${k.toInt()}" } })
        lap("weather ${wx.size} points")
        TripEngine.init(app)
        val t = Trip(dest, now, r, f.pois, f.towns, wx, now, report = report)
        TripEngine.setForTest(t, Settings(), 125.0, 0.0, false, wpg, Double.NaN)
        println("WARNINGS ${TripEngine.plan!!.warnings}")
        Ahead.forPhone(TripEngine).forEach { println("PHONE ${it.title} | ${it.detail}") }
        // Six days out, one night on the way, due at 3 PM local on the second day.
        val off = t.offsetAt(0.0)
        val offEnd = t.offsetAt(r.totalKm)
        val day = Math.floorDiv(now + off, 86400L) * 86400 + 6 * 86400L
        val via = Via(bed.name, bed.lat, bed.lon, true, mid.km, kind = StopKind.NIGHT)
        for (h in listOf(7, 9, 12)) {
            val go = day - off + h * 3600
            val by = day + 86400 - offEnd + 15 * 3600
            TripEngine.setForTest(Trip(dest, go, r, f.pois, f.towns, wx, now, vias = listOf(via), arriveBy = by), Settings(), 136.0, 0.0, false, wpg, Double.NaN)
            val p = TripEngine.plan!!
            println("PHONE == leave $h:00, offsets $off/${t.offsetAt(mid.km)}/$offEnd, spare ${p.spare!! / 60} min, fuel ${p.fuelUsedL.toInt()} L, ${p.warnings}")
            Ahead.forPhone(TripEngine).forEach { println("PHONE ${it.title} | ${it.detail}") }
            assertTrue(p.stops.count { it.night } == 1)
            assertTrue(p.arrival <= by)
        }
        TripEngine.setForTest(t, Settings(), 125.0, 0.0, false, wpg, Double.NaN)
        for ((name, km, kmh) in listOf(Triple("live-start", 0.0, Double.NaN), Triple("live-highway", 150.0, 118.0))) {
            TripEngine.setForTest(t, Settings(), 70.0, km, true, r.pointAt(km), kmh)
            draw(name)
        }
        assertTrue(r.turns.size > 5)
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

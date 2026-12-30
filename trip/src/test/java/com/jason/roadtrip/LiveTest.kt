package com.jason.roadtrip

import android.graphics.Bitmap
import android.graphics.Canvas
import com.jason.roadtrip.car.MapScreen
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Planner
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.core.Ways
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
        for (km in listOf(3.0, 40.0, 150.0, 260.0, 500.0)) {
            val p = r.pointAt(km)
            val way = com.jason.roadtrip.core.Geo.bearing(p, r.pointAt(km + .05))
            println("LIVE road on the way at $km, ${way.toInt()}: ${runCatching { Router.roadName(p, way) }}")
            if (km == 40.0) println("LIVE road raw " + runCatching { Router.roadsAt(p, way).take(1500) })
        }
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
        for (k in StopKind.entries.filter { it != StopKind.PASS }) for (at in listOf(LatLon(51.21, -102.46), LatLon(bed.lat, bed.lon)))
            println("LIVE near ${Planner.townNear(f.towns, r.snap(at).km)} $k " + Search.near(r, r.snap(at).km, k, f.pois).map { "${it.place.name}: ${it.offText()}" })
        val t = Trip(dest, now, r, f.pois, f.towns, wx, now, report = report)
        TripEngine.setForTest(t, Settings(), 125.0, 0.0, false, wpg, Double.NaN)
        println("WARNINGS ${TripEngine.plan!!.warnings}")
        Ahead.forPhone(TripEngine).forEach { println("PHONE ${it.title} | ${it.detail}") }
        // Six days out, one night on the way, due at 3 PM local on the second day.
        val off = t.offsetAt(0.0, TripEngine.now())
        val offEnd = t.offsetAt(r.totalKm, TripEngine.now())
        val day = Math.floorDiv(now + off, 86400L) * 86400 + 6 * 86400L
        val via = Via(bed.name, bed.lat, bed.lon, true, mid.km, kind = StopKind.NIGHT)
        for (h in listOf(7, 9, 12)) {
            val go = day - off + h * 3600
            val by = day + 86400 - offEnd + 15 * 3600
            TripEngine.setForTest(Trip(dest, go, r, f.pois, f.towns, wx, now, vias = listOf(via), arriveBy = by), Settings(), 136.0, 0.0, false, wpg, Double.NaN)
            val p = TripEngine.plan!!
            println("PHONE == leave $h:00, offsets $off/${t.offsetAt(mid.km, TripEngine.now())}/$offEnd, spare ${p.spare!! / 60} min, fuel ${p.fuelUsedL.toInt()} L, ${p.warnings}")
            Ahead.forPhone(TripEngine).forEach { println("PHONE ${it.title} | ${it.detail}") }
            assertTrue(p.stops.count { it.night } == 1)
            assertTrue(p.arrival <= by)
        }
        // By name, around the biggest town on the way.
        f.towns.filter { it.rank == 0 && it.km in 100.0..r.totalKm - 50 }.minByOrNull { it.offKm }?.let { c ->
            for (q in listOf("A&W", "Tim Hortons")) {
                val l = Search.named(r, c.km, q, 0.0, f.pois)
                println("LIVE named $q in ${c.name} " + l.map { "${it.place.name} ${it.place.type} ${it.place.detail}: ${it.offText()}" })
                assertTrue("no $q in ${c.name}", l.isNotEmpty())
                assertTrue(l.zipWithNext().all { (a, b) -> a.cost <= b.cost })
                Thread.sleep(1500)
            }
        }
        TripEngine.setForTest(t, Settings(), 125.0, 0.0, false, wpg, Double.NaN)
        // Along the whole road, without a stop to look around.
        for (q in listOf("A&W", "Fast food")) runCatching {
            Thread.sleep(1500)
            val t1 = System.currentTimeMillis()
            val all = Hunt.search(TripEngine, Hunt.what(q))
            if (q == "A&W") assertTrue(all.none { it.place.name.contains("Law", true) })
            println("LIVE ahead $q: ${all.size} in ${System.currentTimeMillis() - t1} ms, " + all.groupingBy { it.town }.eachCount())
            for (w in listOf(Hunt.Where.ROAD, Hunt.Where.M90)) {
                val t2 = System.currentTimeMillis()
                for ((h, m) in Hunt.measure(TripEngine, r, all, w)) h.addsMin = m
                println("LIVE ahead $q ${Hunt.label(TripEngine, w)} (${System.currentTimeMillis() - t2} ms): " + Hunt.list(TripEngine, all, w).take(8).map { "${it.title()} ${it.km.toInt()} km ${it.offText()} ${it.street()}" })
            }
        }.onFailure { println("LIVE ahead $q failed $it") }
        for ((name, km, kmh) in listOf(Triple("live-start", 0.0, Double.NaN), Triple("live-highway", 150.0, 118.0))) {
            TripEngine.setForTest(t, Settings(), 70.0, km, true, r.pointAt(km), kmh)
            draw(name)
        }
        for ((km, kmh, nm) in listOf(Triple(1.0, 45.0, "live-map-town"), Triple(150.0, 104.0, "live-map-highway"))) {
            val p = r.pointAt(km)
            val q = r.pointAt(km + .1)
            val head = Math.toDegrees(Math.atan2((q.lon - p.lon) * Math.cos(Math.toRadians(p.lat)), q.lat - p.lat))
            TripEngine.setForTest(t, Settings(), 70.0, km, true, p, kmh, head)
            draw(nm, true)
        }
        draw("live-map-weather", true, CarLayout.Side.WEATHER) { light = true }
        for (k in listOf(com.jason.roadtrip.render.Theme.LCARS, com.jason.roadtrip.render.Theme.VICE, com.jason.roadtrip.render.Theme.COCKPIT)) draw("live-theme-${k.name}", true) { theme = k }
        draw("live-map-light", true, safe = android.graphics.Rect(0, 70, 545, 415)) { light = true }
        assertTrue(r.turns.size > 5)
        assertTrue(f.pois.any { it.fuel })
        assertTrue(n > r.pts.size / 3)
        assertTrue(wx.all { it.at(now) != null })
    }

    @Test fun waysAndRoads() {
        assumeTrue(System.getenv("LIVE") == "1")
        val wpg = LatLon(49.8951, -97.1384)
        val regina = LatLon(50.4475, -104.6178)
        val saskatoon = LatLon(52.1318, -106.6608)
        val edmonton = LatLon(53.5462, -113.4937)
        for ((a, b) in listOf(wpg to saskatoon, wpg to regina, regina to saskatoon, saskatoon to edmonton, wpg to edmonton)) {
            val l = Router.ways(a, b)
            println("LIVE ways $a $b")
            for (r in l) println("LIVE way ${r.totalKm.toInt()} km ${TripEngine.hm(r.totalSec)} " +
                r.turns.zipWithNext().groupBy({ it.first.road }, { it.second.km - it.first.km }).mapValues { it.value.sum().toInt() }.entries.sortedByDescending { it.value }.take(4))
            Thread.sleep(1500)
        }
        // Picking a way has to bring the router back to it.
        for ((a, b) in listOf(wpg to saskatoon, saskatoon to edmonton)) Ways.sort(Router.ways(a, b)).let { all -> all.drop(1).forEach { w ->
            Thread.sleep(1500)
            val back = Router.route(listOf(a) + w.through + b)
            println("LIVE again ${w.roads}: ${w.route.totalKm.toInt()} km, through ${w.through.size} points ${back.totalKm.toInt()} km ${TripEngine.hm(back.totalSec)}, same ${Ways.same(back, w.route)}")
            // It may find a few minutes' shortcut on the way, but it mustn't fall back to one of the others.
            assertTrue(back.totalSec < w.route.totalSec + 120 && Math.abs(back.totalKm - w.route.totalKm) < w.route.totalKm * .03)
            assertTrue((all - w).none { Ways.same(back, it.route) })
        } }
        // Whether the forecasts know that Manitoba stopped changing its clocks.
        TripEngine.trip?.wx?.forEach { println("LIVE zone km ${it.km.toInt()} ${it.zone} ${it.utcOffsetSec / 3600}") }
        for (p in listOf(LatLon(49.9, -101.3), LatLon(50.4, -102.6), LatLon(51.2, -110.4), LatLon(48.5, -106.5)))
            com.jason.roadtrip.net.Region.at(p, null).let { println("LIVE region $p ${it?.name} ${it?.country} ${it?.zone} ${it?.ground}") }
        for (p in listOf(LatLon(49.9728, -98.29), LatLon(50.4452, -104.6189), LatLon(49.8951, -97.1384)))
            println("LIVE road name $p ${runCatching { Router.roadName(p, Double.NaN) }}")
        for (town in listOf(true, false)) println("LIVE at ${Search.at(LatLon(51.2, -102.4), town)}")
        // A finger's width off the Yellowhead, seen from far out.
        val off = LatLon(51.12, -101.9)
        for (c in listOf("trunk", "primary", "secondary", "tertiary", "service_other")) {
            println("LIVE road $c ${runCatching { Router.roadNear(off, c)?.let { "$it ${com.jason.roadtrip.core.Geo.km(it, off)} km" } }}")
            Thread.sleep(1200)
        }
    }

    private fun draw(name: String, show: Boolean = false, side: CarLayout.Side? = null, safe: android.graphics.Rect = MapScreen.safeArea(800, 415, null, null), set: CarLayout.() -> Unit = {}) {
        val b = Bitmap.createBitmap(800, 415, Bitmap.Config.ARGB_8888)
        val lay = CarLayout(TripRenderer(TileStore(app) {})).also { it.side = side; it.set() }
        repeat(12) {
            lay.draw(Canvas(b), 800, 415, safe, TripEngine)
            Thread.sleep(700)
        }
        // In the log too, where it can be looked at without downloading the build's files.
        if (show) println("SHOT $name " + java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray().let { java.util.Base64.getEncoder().encodeToString(it) })
        val f = File("build/shots/$name.png")
        f.parentFile!!.mkdirs()
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

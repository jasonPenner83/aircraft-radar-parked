package com.jason.roadtrip

import android.graphics.Bitmap
import android.graphics.Canvas
import android.location.Location
import com.jason.roadtrip.car.MapScreen
import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Move
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.core.Turn
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.render.CarLayout
import com.jason.roadtrip.render.TileStore
import com.jason.roadtrip.render.TripRenderer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import java.util.Random
import java.util.zip.GZIPInputStream
import kotlin.math.cos
import kotlin.math.sqrt

/** Drives real routes, saved from the route service, with Ferrostar and with Road Trip's own directions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FerroTest {
    private companion object {
        /** Shared, because time can't run backwards between tests: the engine is one object. */
        var tick = 0
    }

    private val app get() = RuntimeEnvironment.getApplication()
    private val base = System.currentTimeMillis() / 1000
    private val old = TripEngine.router

    private fun body(n: String) = GZIPInputStream(javaClass.getResourceAsStream("/$n.json.gz")!!).readBytes().decodeToString()
    private fun trip(r: Route, vias: List<Via> = emptyList()) =
        r.pts.last().let { Trip(Place("There", "", it.lat, it.lon), base, r, wxAt = base, vias = vias) }

    @Before fun start() {
        TripEngine.init(app)
        Ferro.use(true)
        TripEngine.router = { _, _ -> throw java.io.IOException("no signal") }
    }

    @After fun stop() {
        TripEngine.onSay = null
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.setForTest(null, Settings(), 100.0, 0.0, false, null, Double.NaN)
        TripEngine.router = old
        Ferro.use(true)
    }

    /** GPS error that drifts the way a phone's does, rather than jumping about. */
    private class Noise(val sd: Double, seed: Long) {
        private val rnd = Random(seed)
        private var x = rnd.nextGaussian() * sd
        private var y = rnd.nextGaussian() * sd
        fun on(p: LatLon): LatLon {
            val k = .85
            x = x * k + rnd.nextGaussian() * sd * sqrt(1 - k * k)
            y = y * k + rnd.nextGaussian() * sd * sqrt(1 - k * k)
            return LatLon(p.lat + y / 111_195, p.lon + x / 111_195 / cos(Math.toRadians(p.lat)))
        }
    }

    private fun fix(p: LatLon, kmh: Double, bearing: Double, acc: Double) {
        tick++
        TripEngine.wallClock = { base + tick }
        TripEngine.onFix(Location("gps").apply {
            latitude = p.lat; longitude = p.lon; speed = (kmh / 3.6).toFloat(); accuracy = acc.toFloat(); this.bearing = bearing.toFloat()
            elapsedRealtimeNanos = 20_000_000_000_000_000L + tick * 1_000_000_000L
        })
        // Let a new route's answer land here. Left waiting, it would hold up the tests after this one.
        while (TripEngine.busy != null) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(1) }
    }

    private class Said(val km: Double, val text: String)
    private class Log(val said: List<Said>, val lost: Int, val worstM: Double)

    /** Town speeds in town, slowing for each turn; [r]'s own pace elsewhere. */
    private fun pace(r: Route, km: Double): Double {
        val i = r.index(km)
        val d = r.cumKm[i + 1] - r.cumKm[i]
        val usual = if (d > 0) (d / (r.cumSec[i + 1] - r.cumSec[i]) * 3600).coerceIn(20.0, 115.0) else 40.0
        val near = r.turns.minOfOrNull { Math.abs(it.km - km) } ?: 9.0
        return minOf(usual, 25 + near * 900)
    }

    private fun drive(r: Route, ferro: Boolean, from: Double, to: Double, sd: Double, seed: Long = 1): Log {
        Ferro.use(ferro)
        TripEngine.setForTest(trip(r), Settings(), 100.0, from, true, r.pointAt(from), 50.0)
        val said = ArrayList<Said>()
        var km = from
        var worst = 0.0
        TripEngine.onSay = { said += Said(km, it) }
        val n = Noise(sd, seed)
        while (km < to && TripEngine.driving) {
            val v = pace(r, km)
            fix(n.on(r.pointAt(km)), v, Geo.bearing(r.pointAt(km), r.pointAt(km + .01)), maxOf(4.0, sd * 1.5))
            worst = maxOf(worst, Math.abs(TripEngine.kmNow - km))
            km += v / 3600
        }
        TripEngine.onSay = null
        return Log(said, said.count { it.text == "Finding a new route" }, worst * 1000)
    }

    private fun core(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), "")

    /** For each turn: how many metres before it its own words were spoken. Null = never. */
    private fun last(l: Log, r: Route, from: Double, to: Double): List<Pair<Turn, Double?>> =
        r.turns.filter { it.km in from..to && it.move != Move.ARRIVE }.map { t ->
            t to l.said.filter { core(it.text) == core(t.say) && t.km - it.km in -.05..1.0 }.minOfOrNull { (t.km - it.km) * 1000 }
        }

    @Test fun readsTheRoute() {
        val r = Ferro.parse(body("town"))
        assertEquals(11.58, r.totalKm, .05)
        assertEquals(1050.0, r.totalSec, 5.0)
        r.turns.forEach { println("TURN ${"%.2f".format(it.km)} ${it.move} | ${it.text} | ${it.say}") }
        assertEquals(listOf(Move.RIGHT, Move.LEFT, Move.RAMP_LEFT, Move.LEFT, Move.LEFT, Move.RIGHT, Move.ARRIVE), r.turns.map { it.move })
        assertEquals("Turn right onto PTH 1 West/Broadway", r.turns[0].text)
        assertEquals("Turn right onto Highway 1 West, Broadway", r.turns[0].say)
        assertEquals("You have arrived", r.turns.last().say)
        assertTrue("limits come with the route", r.limit.count { it.isNaN() } < r.pts.size / 2)
        val long = Ferro.parse(body("long"))
        println("SIZE raw ${long.raw!!.length} of ${body("long").length}, limits known ${long.limit.count { !it.isNaN() }} of ${long.pts.size}")
        // A trip that's been saved still has what Ferrostar needs.
        val back = TripJson.read(TripJson.write(trip(long)))
        assertEquals(long.raw, back.route.raw)
        assertNull(TripJson.read(TripJson.write(trip(Fake.route()))).route.raw)
    }

    @Test fun compareInTown() {
        val r = Ferro.parse(body("town"))
        for (sd in listOf(0.0, 5.0, 12.0)) for (f in listOf(true, false)) {
            val runs = (1L..3L).map { drive(r, f, 0.0, r.totalKm, sd, it) }
            if (sd < 12) runs[0].said.forEach { println("  %s %.0f m  %s".format(Locale.US, if (f) "F" else "R", (r.turns.first { t -> t.km >= it.km - .02 }.km - it.km) * 1000, it.text)) }
            val at = runs.flatMap { last(it, r, 0.0, 99.0).map { p -> p.second } }
            println("TOWN sd=$sd ${name(f)} said=${runs.map { it.said.size }} missed=${at.count { it == null }}/${at.size} lastWordsM=${at.filterNotNull().map { it.toInt() }} falseReroutes=${runs.sumOf { it.lost }} worstPlaceM=${runs.maxOf { it.worstM }.toInt()}")
            if (f) {
                assertEquals("turns spoken", 0, at.count { it == null })
                assertEquals("false reroutes", 0, runs.sumOf { it.lost })
                runs.forEach { l -> assertEquals("said twice", l.said.size, l.said.distinctBy { it.text }.size) }
            }
        }
    }

    @Test fun compareOnTheHighway() {
        val r = Ferro.parse(body("long"))
        for (sd in listOf(5.0, 12.0)) for (f in listOf(true, false)) {
            var lost = 0; var worst = 0.0; val at = ArrayList<Double?>(); var said = 0; val miss = ArrayList<String>()
            var from = 0.0
            // The 3 km before each turn, joined up when they overlap. The straight parts hold nothing.
            for (g in groups(r)) {
                val l = drive(r, f, g.first, g.second, sd, 7)
                lost += l.lost; worst = maxOf(worst, l.worstM); said += l.said.size
                last(l, r, g.first, g.second).forEach { at += it.second; if (it.second == null) miss += "${it.first.say} <- ${l.said.map { s -> s.text }.takeLast(4)}" }
                from = g.second
            }
            println("HIGHWAY sd=$sd ${name(f)} said=$said missed=${at.count { it == null }}/${at.size} lastWordsM=${at.filterNotNull().map { it.toInt() }} falseReroutes=$lost worstPlaceM=${worst.toInt()}")
            miss.forEach { println("   missed: $it") }
            if (f) { assertEquals(0, at.count { it == null }); assertEquals(0, lost) }
        }
    }

    private fun groups(r: Route): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        for (t in r.turns.filter { it.move != Move.ARRIVE }) {
            val a = (t.km - 3).coerceAtLeast(0.0)
            if (out.isNotEmpty() && a <= out.last().second) out[out.size - 1] = out.last().first to t.km + .4
            else out += a to t.km + .4
        }
        return out
    }

    private fun name(f: Boolean) = if (f) "FERROSTAR" else "ROADTRIP "

    @Test fun compareWrongTurns() {
        val r = Ferro.parse(body("town"))
        for (sd in listOf(0.0, 5.0)) for (f in listOf(true, false)) {
            val secs = r.turns.filter { it.move != Move.ARRIVE }.map { t ->
                Ferro.use(f)
                val from = (t.km - .4).coerceAtLeast(0.0)
                TripEngine.setForTest(trip(r), Settings(), 100.0, from, true, r.pointAt(from), 50.0)
                var at = -1
                val n = Noise(sd, 3)
                // Straight on past the turn at 50 km/h.
                val a = r.pointAt(t.km - .03); val b = r.pointAt(t.km - .001)
                val dir = Geo.bearing(a, b)
                var s = 0
                TripEngine.onSay = { if (it == "Finding a new route" && at < 0) at = s }
                for (k in 1..29) fix(n.on(r.pointAt(from + (t.km - from) * k / 29)), 50.0, dir, maxOf(4.0, sd * 1.5))
                while (s < 60 && at < 0) {
                    s++
                    val d = s * 50 / 3.6
                    val p = r.pointAt(t.km)
                    fix(n.on(LatLon(p.lat + d * cos(Math.toRadians(dir)) / 111_195, p.lon + d * Math.sin(Math.toRadians(dir)) / 111_195 / cos(Math.toRadians(p.lat)))), 50.0, dir, maxOf(4.0, sd * 1.5))
                }
                TripEngine.onSay = null
                at
            }
            println("WRONG TURN sd=$sd ${name(f)} seconds to notice, by turn: $secs")
            if (f) assertTrue("$secs", secs.count { it in 1..15 } >= secs.size - 1)
        }
    }

    @Test fun picksUpPartWayAndGetsBackOn() {
        val r = Ferro.parse(body("long"))
        // The app restarts 700 km in.
        TripEngine.setForTest(trip(r), Settings(), 100.0, 700.0, true, r.pointAt(700.0), 100.0)
        fix(r.pointAt(700.02), 100.0, 0.0, 5.0)
        assertEquals(700.02, TripEngine.kmNow, .01)
        // A detour with no signal, rejoining 40 km on.
        val off = r.pointAt(701.0).let { LatLon(it.lat + .02, it.lon) }
        repeat(5) { fix(off, 80.0, 0.0, 5.0) }
        assertTrue(TripEngine.kmNow < 702)
        repeat(2) { fix(r.pointAt(740.0 + it * .02), 100.0, 0.0, 5.0) }
        assertEquals(740.02, TripEngine.kmNow, .01)
        assertNotNull(Ferro.follow(r, Location("gps").apply { r.pointAt(740.05).let { latitude = it.lat; longitude = it.lon } }, 740.02))
        // An older saved trip has nothing for Ferrostar, so the old directions carry on.
        val t = Fake.trip(base)
        TripEngine.setForTest(t, Settings(), 80.0, 1.0, true, t.route.pointAt(1.0), 50.0)
        val said = ArrayList<String>()
        TripEngine.onSay = { said += it }
        var km = 1.0
        while (km < 2.1) { km += .014; fix(t.route.pointAt(km), 50.0, 0.0, 5.0) }
        assertTrue("$said", said.contains("Turn right onto Portage Avenue"))
    }

    @Test fun ownStopsAreStillAnnounced() {
        val r = Ferro.parse(body("town"))
        val p = r.pointAt(5.0)
        TripEngine.setForTest(trip(r, listOf(Via("Tim Hortons", p.lat, p.lon, true, 5.0))), Settings(), 100.0, 4.0, true, r.pointAt(4.0), 50.0)
        val said = ArrayList<String>()
        TripEngine.onSay = { said += it }
        var km = 4.0
        while (km < 5.2) { fix(r.pointAt(km), 50.0, 0.0, 5.0); km += .014 }
        println("STOP $said")
        assertEquals(1, said.count { it.contains("Tim Hortons") && it.startsWith("In ") })
        assertEquals(1, said.count { it == "You're at Tim Hortons" })
    }

    @Test fun speedAndLanes() {
        val long = Ferro.parse(body("long"))
        TripEngine.setForTest(trip(long), Settings(), 100.0, 0.0, true, long.pointAt(0.0), 50.0)
        val t0 = System.nanoTime()
        assertNotNull(Ferro.follow(long, Location("gps").apply { long.pointAt(0.0).let { latitude = it.lat; longitude = it.lon } }, 0.0))
        println("COST first fix ${(System.nanoTime() - t0) / 1_000_000} ms")
        var worst = 0L; var sum = 0L; var n = 0
        for (i in 0 until 300) {
            val p = long.pointAt(i * .02)
            val l = Location("gps").apply { latitude = p.lat; longitude = p.lon; accuracy = 5f }
            val a = System.nanoTime(); Ferro.follow(long, l, i * .02); val d = System.nanoTime() - a
            if (i > 100) { worst = maxOf(worst, d); sum += d; n++ }
        }
        println("COST each fix ${sum / n / 1000} us, worst ${worst / 1000} us")

        val r = Ferro.parse(body("town"))
        val ramp = r.turns.first { it.move == Move.RAMP_LEFT }
        TripEngine.setForTest(trip(r), Settings(), 100.0, ramp.km - .5, true, r.pointAt(ramp.km - .5), 60.0)
        for (i in 0..14) fix(r.pointAt(ramp.km - .5 + i * .02), 60.0, 170.0, 5.0)
        println("LANES ${Ferro.lanes()}")
        assertTrue(Ferro.lanes().any { it.second })
        for ((w, h, nm) in listOf(Triple(800, 415, "lanes"), Triple(1280, 720, "lanes-wide"))) {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            CarLayout(TripRenderer(TileStore(app) {})).draw(Canvas(b), w, h, MapScreen.safeArea(w, h, null, null), TripEngine)
            File("build/shots/$nm.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}

package com.jason.roadtrip

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.location.Location
import androidx.car.app.model.ListTemplate
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.TestCarContext
import androidx.lifecycle.Lifecycle
import com.jason.roadtrip.car.AheadScreen
import com.jason.roadtrip.car.FindScreen
import com.jason.roadtrip.car.MapScreen
import com.jason.roadtrip.car.MenuScreen
import com.jason.roadtrip.car.SpotScreen
import com.jason.roadtrip.car.StopScreen
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Road
import com.jason.roadtrip.core.RoadReport
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.net.Along
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.render.CarLayout
import com.jason.roadtrip.render.TileStore
import com.jason.roadtrip.render.TripRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarScreenTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val now get() = System.currentTimeMillis() / 1000

    @Before fun setUp() {
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.init(app)
    }

    private fun put(km: Double, kmh: Double, fuel: Double = 70.0) {
        val t = Fake.trip(now)
        TripEngine.setForTest(t, Settings(tankL = 87.0), fuel, km, true, t.route.pointAt(km), kmh)
    }

    private fun shot(name: String, w: Int = 800, h: Int = 415, side: CarLayout.Side? = null, safe: android.graphics.Rect = MapScreen.safeArea(w, h, null, null), set: CarLayout.() -> Unit = {}) {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        CarLayout(TripRenderer(TileStore(app) {})).also { it.side = side; it.set() }.draw(Canvas(b), w, h, safe, TripEngine)
        val f = File("build/shots/$name.png")
        f.parentFile!!.mkdirs()
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun arrivalAtThisSpeedAndAtTheLimit() {
        TripEngine.wallClock = { 1_700_000_000L }
        put(60.0, 120.0)
        val fast = TripEngine.arrivals()!!
        // The gap is what the pace panel says is saved, less any extra fuel stop.
        assertEquals(TripEngine.pace!!.netMinutes, (fast.limit - fast.mine) / 60.0, .1)
        assertTrue(fast.limit > TripEngine.now() + TripEngine.plan!!.stops.sumOf { it.minutes * 60L })
        // Slow for the weather: no advice, but the later arrival still shows.
        put(60.0, 85.0); shot("slow")
        assertNull(TripEngine.pace)
        assertTrue(TripEngine.arrivals()!!.let { it.mine > it.limit })
        put(60.0, 110.0)
        assertTrue(TripEngine.arrivals()!!.let { it.mine == it.limit })
        put(1.0, 60.0)
        assertNull(TripEngine.arrivals())
    }

    @Test fun listsEveryStopWithBothArrivals() {
        // Late in the evening, so the last ones fall on the next day.
        val night = now / 86400 * 86400 + 86400 + 1 * 3600
        TripEngine.wallClock = { night }
        val t = ownStops(Fake.trip(now)).let { it.copy(vias = it.vias + it.route.pointAt(420.0).let { p -> Via("Motel", p.lat, p.lon, true, 420.0, StopKind.NIGHT) }) }
        fun go(km: Double, kmh: Double) = TripEngine.setForTest(t, Settings(tankL = 87.0), 70.0, km, true, t.route.pointAt(km), kmh)
        go(60.0, 118.0); shot("stops", side = CarLayout.Side.STOPS); shot("stops-wide", 1280, 720, CarLayout.Side.STOPS)
        val l = TripEngine.stopTimes()
        assertEquals(TripEngine.plan!!.stops.count { it.km > 60 } + 1, l.size)
        assertNull(l.last().stop)
        assertTrue(l.all { it.mine!! <= it.limit })
        assertTrue(l.zipWithNext().all { (a, b) -> a.limit < b.limit && a.mine!! < b.mine!! })
        // The same numbers as the arrival card.
        val a = TripEngine.arrivals()!!
        assertTrue(l.any { it.mine == a.mine && it.limit == a.limit })
        // After a night, the morning's start is the same however early the truck got in.
        val bed = l.indexOfFirst { it.stop?.night == true }
        val morning = l[bed].stop!!.let { it.eta + it.minutes * 60L }
        assertEquals(com.jason.roadtrip.core.Pace.seconds(t.route, l[bed].km, l[bed + 1].km, 0.0), (l[bed + 1].limit - morning).toDouble(), 2.0)
        // In town there's only the plan.
        go(1.0, 45.0); shot("stops-town", side = CarLayout.Side.STOPS)
        assertTrue(TripEngine.stopTimes().all { it.mine == null })
        assertEquals(TripEngine.plan!!.arrival, TripEngine.stopTimes().last().limit)
        put(60.0, 118.0, 87.0); shot("stops-few", side = CarLayout.Side.STOPS)
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
    }

    @Test fun weatherAtStopsAndWarnings() {
        val t = ownStops(Fake.trip(now))
        fun go(km: Double) = TripEngine.setForTest(t, Settings(tankL = 87.0), 70.0, km, true, t.route.pointAt(km), 108.0)
        go(60.0); shot("wx", side = CarLayout.Side.WEATHER); shot("wx-wide", 1280, 720, CarLayout.Side.WEATHER)
        val w = Ahead.warnings(TripEngine)
        println("WARN " + w.map { "${it.wx.label} ${it.from.toInt()}-${it.to.toInt()}" })
        assertEquals(2, w.size)
        val l = Ahead.weatherList(TripEngine)
        assertEquals(TripEngine.plan!!.stops.count { it.km > 60 } + w.size + 1, l.size)
        assertTrue(l.zipWithNext().all { (a, b) -> a.km <= b.km })
        // Quiet until it's close, then shown until the truck is well into it.
        assertNull(Ahead.entering(TripEngine))
        go(w[0].from - 20); assertEquals(w[0].from, Ahead.entering(TripEngine)!!.from, .1); shot("wx-near")
        go(w[0].from + 5); assertEquals(w[0].from, Ahead.entering(TripEngine)!!.from, .1); shot("wx-in", side = CarLayout.Side.WEATHER)
        go(w[0].from + 12); assertNull(Ahead.entering(TripEngine))
    }

    /** With the track up, the truck stays put on the screen and the road ahead goes up from it, whichever way it drives. */
    @Test fun trackUpKeepsTheRoadAheadUp() {
        put(30.0, 100.0)
        val r = Fake.trip(now).route
        val base = now
        for (i in 0..8) fix(r.pointAt(30.0 + i * .028), 100.0, base, 278f)
        val ren = TripRenderer(TileStore(app) {})
        val b = Bitmap.createBitmap(800, 415, Bitmap.Config.ARGB_8888)
        CarLayout(ren).draw(Canvas(b), 800, 415, MapScreen.safeArea(800, 415, null, null), TripEngine)
        val m = android.graphics.Matrix().apply { setRotate(ren.cam.turn, 400f, 207.5f) }
        val k = ren.cam.size(ren.tileSize())
        fun on(p: LatLon) = floatArrayOf(((com.jason.roadtrip.render.Camera.wx(p.lon) - ren.cam.x) * k + 400).toFloat(), ((com.jason.roadtrip.render.Camera.wy(p.lat) - ren.cam.y) * k + 207.5).toFloat()).also { m.mapPoints(it) }
        val truck = on(TripEngine.here!!)
        val ahead = on(r.pointAt(TripEngine.kmNow + 2))
        println("TRACK ${truck.toList()} ${ahead.toList()}")
        assertTrue(truck[0] in 380f..700f && truck[1] in 210f..330f)
        assertTrue(ahead[1] < truck[1] - 20 && Math.abs(ahead[0] - truck[0]) < 20)
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
    }

    @Test fun lightByDay() {
        val seen = List(3) { TripEngine.look.also { TripEngine.nextLook() } }
        assertEquals(TripEngine.Look.entries, seen)
        assertEquals(TripEngine.Look.AUTO, TripEngine.look)
        val b = Bitmap.createBitmap(800, 415, Bitmap.Config.ARGB_8888)
        put(290.0, 118.0)
        for (on in listOf(true, false)) {
            CarLayout(TripRenderer(TileStore(app) {})).also { it.light = on }.draw(Canvas(b), 800, 415, MapScreen.safeArea(800, 415, null, null), TripEngine)
            assertEquals(on, android.graphics.Color.luminance(b.getPixel(600, 20)) > .5)
            // The phone draws with the same colours and stays dark.
            assertTrue(!com.jason.roadtrip.render.Ink.light)
        }
        shot("light") { light = true }
        shot("light-weather", side = CarLayout.Side.WEATHER) { light = true }
        shot("light-stops", side = CarLayout.Side.STOPS) { light = true }
        
        put(60.0, 118.0)
        shot("light-route") { light = true; overview = true }
        TripEngine.setForTest(null, Settings(tankL = 87.0), 87.0, 0.0, false, LatLon(49.9, -97.1), Double.NaN)
        shot("light-empty") { light = true }
    }

    @Test fun everyThemeIsReadable() {
        fun lum(c: Long): Double = listOf(16 to .2126, 8 to .7152, 0 to .0722).sumOf { (sh, w) ->
            val v = (c shr sh and 0xFF) / 255.0
            w * if (v <= .03928) v / 12.92 else Math.pow((v + .055) / 1.055, 2.4)
        }
        fun contrast(a: Long, b: Long) = (maxOf(lum(a), lum(b)) + .05) / (minOf(lum(a), lum(b)) + .05)
        for (t in com.jason.roadtrip.render.Theme.entries) {
            val k = t.colours
            if (k != null) {
                for ((x, y) in listOf(k.text to k.panel, k.dim to k.panel, k.amber to k.panel, k.red to k.panel, k.green to k.panel, k.route to k.bg,
                    k.onCard to k.card, k.onCard to k.cardEnd, k.onCardDim to k.card, k.onCardDim to k.cardEnd, k.onThen to k.then))
                    assertTrue("${t.label} ${x.toString(16)} on ${y.toString(16)}: ${contrast(x, y)}", contrast(x, y) >= 3.5)
            }
            put(290.0, 118.0)
            shot("theme-${t.name}", side = CarLayout.Side.WEATHER) { theme = t }
            put(60.0, 118.0)
            shot("theme-${t.name}-card", safe = android.graphics.Rect(0, 70, 545, 415)) { theme = t }
            
            assertEquals(com.jason.roadtrip.render.Theme.STANDARD, com.jason.roadtrip.render.Ink.theme)
        }
        assertEquals(6, (com.jason.roadtrip.car.ThemeScreen(TestCarContext.createCarContext(app)).onGetTemplate() as ListTemplate).singleList!!.items.size)
    }

    /** Winter 2026: Manitoba stays an hour ahead of Saskatchewan and Alberta all year. */
    @Test fun saysWhichTimeZone() {
        val z = com.jason.roadtrip.core.Zones
        val dec = 1797000000L
        assertEquals(-5 * 3600, z.offset("America/Winnipeg", dec)); assertEquals(-6 * 3600, z.offset("America/Regina", dec))
        assertEquals(-6 * 3600, z.offset("America/Edmonton", dec)); assertEquals(-7 * 3600, z.offset("America/Vancouver", dec))
        assertEquals(-5 * 3600, z.offset("America/Toronto", dec)); assertEquals(-4 * 3600, z.offset("America/Toronto", dec + 200 * 86400))
        // The last winter with a change.
        assertEquals(-6 * 3600, z.offset("America/Winnipeg", 1768500000L)); assertEquals(-7 * 3600, z.offset("America/Edmonton", 1768500000L))
        assertNull(z.offset("Nowhere/Else", dec))
        // Kirkella is in Manitoba and Fleming in Saskatchewan, 12 km on. Then Lloydminster's two sides, Kenora and Banff.
        assertEquals("America/Winnipeg", z.at(LatLon(50.03, -101.36))); assertEquals("America/Regina", z.at(LatLon(50.08, -101.52)))
        assertEquals("America/Regina", z.at(LatLon(53.28, -109.95))); assertEquals("America/Edmonton", z.at(LatLon(53.28, -110.05)))
        assertNull(z.at(LatLon(49.77, -94.49))); assertNull(z.at(LatLon(51.18, -115.57))); assertNull(z.at(LatLon(48.2, -101.3)))

        val base = dec
        TripEngine.wallClock = { base }
        val t = Fake.trip(base)
        val end = t.route.totalKm
        TripEngine.setForTest(t, Settings(tankL = 87.0), 87.0, 60.0, true, t.route.pointAt(60.0), 100.0)
        // Leaving Manitoba: its own times are plain, the ones past the border say so.
        assertNull(TripEngine.clocks())
        assertFalse(TripEngine.timeAt(base, 100.0).endsWith("MB"))
        assertTrue(TripEngine.timeAt(base, end).endsWith(" SK"))
        assertEquals(-6 * 3600, t.offsetAt(end, base))
        shot("zone-mb"); shot("zone-mb-stops", side = CarLayout.Side.STOPS); shot("zone-mb-weather", side = CarLayout.Side.WEATHER)
        
        val km = end - 60
        TripEngine.setForTest(t, Settings(tankL = 87.0), 87.0, km, true, t.route.pointAt(km), 100.0)
        val k = TripEngine.clocks()!!
        println("CLOCKS ${k.here} | ${k.home}")
        assertTrue(k.here.endsWith(" SK") && k.home.endsWith(" MB"))
        assertFalse(TripEngine.timeAt(base, end).endsWith("SK"))
        assertTrue(TripEngine.timeAt(base, 60.0).endsWith(" MB"))
        assertEquals(k.home, Whereabouts.lines(TripEngine).first { it.name == "Home time" }.value)
        assertEquals("Saskatchewan time, UTC−6", Whereabouts.lines(TripEngine).first { it.name == "Time zone" }.value)
        shot("zone-sk"); shot("zone-sk-stops", side = CarLayout.Side.STOPS); shot("zone-sk-info", side = CarLayout.Side.INFO)
        shot("zone-sk-card", safe = android.graphics.Rect(0, 70, 545, 415)); shot("zone-sk-wide", 1280, 720)
        TripEngine.setHome("America/Regina"); assertNull(TripEngine.clocks()); TripEngine.setHome("America/Winnipeg")
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
    }

    @Test fun arrivalFollowsThePaceThatWasHeld() {
        val t = Fake.trip(now)
        val r = t.route
        val base = now
        TripEngine.wallClock = { base }
        var km = 100.0
        TripEngine.setForTest(t, Settings(tankL = 200.0, autoBreaks = false), 200.0, km, true, r.pointAt(km), Double.NaN)
        var sec = 0L
        fun go(kmh: Double, seconds: Int) = repeat(seconds) {
            sec++
            km += kmh / 3600
            TripEngine.wallClock = { base + sec }
            val p = r.pointAt(km)
            TripEngine.onFix(Location("gps").apply {
                latitude = p.lat; longitude = p.lon; speed = (kmh / 3.6).toFloat()
                elapsedRealtimeNanos = 110_000_000_000_000_000L + sec * 1_000_000_000L
            })
        }
        go(80.0, 8); assertNull(TripEngine.barTimes())
        assertTrue(TripEngine.findingPace())
        shot("one-eta-finding")
        // Limits missing for a moment don't start it over.
        val known = r.limit.copyOf()
        r.limit.fill(Double.NaN); go(80.0, 3); known.copyInto(r.limit)
        go(80.0, 10); assertNotNull(TripEngine.barTimes())
        assertFalse(TripEngine.findingPace())
        go(118.0, 600)
        assertEquals(8.0, TripEngine.kept, 1.0)
        val before = TripEngine.barTimes()!!
        // Slowing for a town and speeding up again: the arrival only moves by the time that cost.
        for (v in listOf(100.0, 80.0, 60.0, 73.0, 90.0, 105.0)) go(v, 6)
        val after = TripEngine.barTimes()!!
        println("PACE ${TripEngine.kept} ${before.mine} ${after.mine}")
        assertEquals(8.0, TripEngine.kept, 1.0)
        assertTrue("${after.mine - before.mine}", after.mine - before.mine in 0..60)
        assertEquals(after.mine, TripEngine.etaOf(r.totalKm, 0))
        // The turn card agrees with the bar about the same place.
        assertEquals(after.mine.toDouble(), TripEngine.now() + TripEngine.untilTurn(r.totalKm), 5.0)
        shot("one-eta")
        // Fog: a slower pace that's kept up does count.
        go(85.0, 600)
        assertTrue("${TripEngine.kept}", TripEngine.kept < -18)
        assertTrue(TripEngine.barTimes()!!.let { it.mine > it.limit })
        shot("one-eta-slow")
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.endDrive()
    }

    @Test fun missingLimitsAreFetchedOnTheRoad() {
        val t = Fake.trip(now)
        val r = t.route
        r.limit.fill(Double.NaN)
        val was = TripEngine.askLimits
        val asked = ArrayList<IntRange>()
        var down = true
        TripEngine.askLimits = { route, part ->
            synchronized(asked) { asked += part }
            if (down) throw java.io.IOException("no signal")
            route.limit.fill(110.0, part.first, part.last)
            // One corner has no limit on the map. It must not be asked about for ever.
            route.limit[part.first] = Double.NaN
            route.asked.fill(true, part.first, part.last)
            part.count()
        }
        TripEngine.setForTest(t, Settings(tankL = 87.0), 87.0, 100.0, true, r.pointAt(100.0), 100.0, top = true)
        var sec = 0L
        val base = now
        fun fix() {
            sec += 40
            TripEngine.wallClock = { base + sec }
            val p = r.pointAt(100.0)
            TripEngine.onFix(Location("gps").apply {
                latitude = p.lat; longitude = p.lon; speed = 0f
                elapsedRealtimeNanos = 90_000_000_000_000_000L + sec * 1_000_000_000L
            })
        }
        fun pause() {
            Thread.sleep(15)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
        fix()
        settle { synchronized(asked) { asked.size == 1 } }
        // It backs off while there's no signal.
        pause(); fix(); pause()
        assertEquals(1, synchronized(asked) { asked.size })
        assertTrue(r.limitAt(100.0).isNaN())
        down = false
        repeat(60) { fix(); pause() }
        assertEquals(110.0, r.limitAt(101.0), .1)
        assertNull(r.unasked(100.0))
        // The nearest road came first, and nothing behind the truck.
        assertTrue(asked.all { it.first >= r.index(100.0) })
        val n = asked.size
        repeat(5) { fix(); pause() }
        assertEquals(n, asked.size)
        TripEngine.askLimits = was
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.endDrive()
    }

    @Test fun theInfoPageSaysWhereTheTruckIs() {
        val sask = java.time.ZoneId.of("America/Regina")
        put(60.0, 104.0)
        fun lines() = Whereabouts.lines(TripEngine).associate { it.name to it.value }
        Whereabouts.setForTest(null, Double.NaN, Double.NaN)
        assertEquals("Manitoba", lines()["Province"])
        shot("info-bare", side = CarLayout.Side.INFO)
        Whereabouts.setForTest(com.jason.roadtrip.net.Region(TripEngine.here!!, "Saskatchewan", "Canada", sask, 570.0), 577.4, 4.0, "Trans-Canada Highway · SK 1", 60.0)
        val l = lines()
        println("INFO $l")
        assertEquals("Manitoba", l["Province"])
        assertEquals("104 km/h, limit 110", l["Speed"])
        assertEquals("Trans-Canada Highway · SK 1", l["Road"])
        val made = TripEngine.trip!!.route.turns
        TripEngine.trip!!.route.turns = listOf(com.jason.roadtrip.core.Turn(59.0, com.jason.roadtrip.core.Move.RIGHT, "x", "Grid 640", "x"))
        assertEquals("Trans-Canada Highway · SK 1", lines()["Road"])
        Whereabouts.setForTest(Whereabouts.region, 577.4, 4.0, "Trans-Canada Highway", 58.0)
        assertEquals("Grid 640", lines()["Road"])
        TripEngine.trip!!.route.turns = made
        Whereabouts.setForTest(Whereabouts.region, 577.4, 4.0, "Trans-Canada Highway · SK 1", 60.0)
        val router = com.jason.roadtrip.net.Router
        assertEquals("Trans-Canada Highway · SK 1", router.parseRoadName("""[{"edges":[{"edge_info":{"names":["Trans-Canada Highway","SK 1","TCH"]}},{"edge_info":{"names":["Grid 640"]}}]}]"""))
        assertNull(router.parseRoadName("""[{"edges":[{"edge_info":{"names":[]}}]}]"""))
        assertNull(router.parseRoadName("""[{"edges":null}]"""))
        // An unnamed ramp beside the highway, and the crossing road a little farther off.
        assertEquals("SK 1", router.parseRoadName("""[{"edges":[{"distance":20.0,"edge_info":{"names":["Grid 640"]}},{"distance":2.0,"edge_info":{}},{"distance":6.0,"edge_info":{"names":["SK 1"]}}]}]"""))
        assertEquals("577 m (1,894 ft)", l["Altitude"])
        assertTrue(l["Time zone"], l.getValue("Time zone").startsWith("Manitoba time"))
        assertTrue(l.getValue("Position").contains("° N, ") && l.getValue("Position").endsWith("W  ±4 m"))
        shot("info", side = CarLayout.Side.INFO)
        shot("info-card", side = CarLayout.Side.INFO, safe = android.graphics.Rect(0, 70, 545, 415))
        // Without a height from GPS there's still the height of the ground.
        Whereabouts.setForTest(com.jason.roadtrip.net.Region(TripEngine.here!!, "Montana", "United States", java.time.ZoneId.of("America/Denver"), 970.0), Double.NaN, 4.0)
        assertEquals("970 m (3,182 ft)", lines()["Ground height"])
        TripEngine.setForTest(null, Settings(), 87.0, 0.0, false, LatLon(48.5, -106.5), 0.0)
        assertTrue(lines().getValue("State").startsWith("Montana, "))
        assertTrue(lines().getValue("Time zone").startsWith("Mountain time"))
        shot("info-empty", side = CarLayout.Side.INFO)
        val (zone, high) = com.jason.roadtrip.net.Region.sky("""{"elevation":577.0,"timezone":"America/Regina","current":{}}""")
        assertEquals(sask, zone); assertEquals(577.0, high, .1)
        assertEquals("Manitoba" to "Canada", com.jason.roadtrip.net.Region.place("""{"features":[{"properties":{"state":"Manitoba","country":"Canada"}}]}"""))
        assertNull(com.jason.roadtrip.net.Region.place("""{"features":[]}"""))
        Whereabouts.setForTest(null, Double.NaN, Double.NaN)
    }

    @Test fun asksForARestInsteadOfPlanningOne() {
        val t = Fake.trip(now)
        fun go(km: Double, auto: Boolean) = TripEngine.setForTest(t, Settings(tankL = 200.0, breakEveryMin = 60, autoBreaks = auto), 200.0, km, true, t.route.pointAt(km), 100.0)
        go(0.0, true); assertTrue(TripEngine.plan!!.stops.any { it.rest })
        go(0.0, false); assertTrue(TripEngine.plan!!.stops.isEmpty())
        val asked = ArrayList<com.jason.roadtrip.Alert>()
        TripEngine.onAlert = { asked += it }
        val base = now
        var i = 0
        var km = 0.0
        while (km < 190) {
            i++
            km += .7
            TripEngine.wallClock = { base + i * 25L }
            val p = t.route.pointAt(km)
            TripEngine.onFix(Location("gps").apply {
                latitude = p.lat; longitude = p.lon; speed = 28f
                elapsedRealtimeNanos = 50_000_000_000_000_000L + i * 25_000_000_000L
            })
        }
        TripEngine.onAlert = null
        val q = asked.filter { it.ask }
        println("ASKED " + asked.map { it.title + " | " + it.text })
        // After an hour, and again half an hour later.
        assertEquals(2, q.size)
        val spot = TripEngine.restSpot()!!
        val at = t.route.snap(LatLon(spot.lat, spot.lon)).km
        assertTrue("$at", at > TripEngine.kmNow + 3 && at < TripEngine.kmNow + 91)
        val old = TripEngine.router
        TripEngine.router = { _, _ -> t.route }
        val said = TripEngine.restSoon()
        settle { TripEngine.trip!!.vias.any { it.kind == StopKind.BREAK && it.name == spot.name } }
        TripEngine.router = old
        assertTrue(said, said.startsWith("Rest at ${spot.name}"))
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.endDrive()
    }

    @Test fun theArrivalBarSwitchesToTheNextStop() {
        put(60.0, 118.0)
        val day = TripEngine.barTimes()!!
        assertEquals(TripEngine.arrivals()!!.mine, day.mine)
        TripEngine.swapBar()
        val next = TripEngine.barTimes()!!
        assertEquals(TripEngine.plan!!.stops.first { it.km > 60 }.km, next.km, .01)
        assertTrue(next.mine < day.mine)
        shot("bar-next")
        TripEngine.swapBar()
        assertEquals(day.km, TripEngine.barTimes()!!.km, .01)
    }

    /** Android Auto's media card covers the right of the map without making the map itself smaller. */
    @Test fun fitsBesideTheMediaCard() {
        fun area(top: Int, right: Int) = android.graphics.Rect(0, top, right, 415)
        val safe = MapScreen.safeArea(800, 415, area(70, 545), area(0, 545))
        assertEquals(area(70, 545), safe)
        // One area can arrive before the other.
        assertEquals(area(70, 545), MapScreen.safeArea(800, 415, area(70, 728), area(0, 545)))
        assertEquals(area(70, 728), MapScreen.safeArea(800, 415, area(70, 728), area(0, 800)))
        put(60.0, 118.0)
        shot("card", safe = safe)
        shot("card-buttons", safe = safe) { buttonsUp = true }
        shot("card-stops", side = CarLayout.Side.STOPS, safe = safe)
        shot("card-weather", side = CarLayout.Side.WEATHER, safe = safe) { buttonsUp = true }
        shot("card-route", safe = safe) { overview = true }
        
        put(1.7, 52.0)
        shot("card-town", safe = safe)
        put(285.0, 104.0)
        shot("card-warning", safe = safe)
        // Smaller still.
        put(60.0, 118.0)
        shot("card-small", safe = area(70, 400))
    }

    @Test fun drawsThePlainMap() {
        put(60.0, 118.0); shot("map-far")
        put(1.7, 52.0); shot("map-turn")
        put(61.6, 108.0); shot("map-then")
        put(60.0, 118.0); shot("map-wide", 1280, 720)
        // Arriving after midnight, when the times carry a day.
        val night = now / 86400 * 86400 + 86400 + 4 * 3600
        TripEngine.wallClock = { night }
        put(60.0, 118.0); shot("map-late")
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        // Heading west, the truck sits to the right with the road ahead of it in view.
        val r = Fake.trip(now).route
        put(30.0, 100.0)
        val at = now
        for (i in 0..8) fix(r.pointAt(30.0 + i * .028), 100.0, at, 278f)
        assertTrue(TripEngine.trackUp)
        shot("map-track")
        TripEngine.turnMap(false)
        shot("map-west")
        TripEngine.turnMap(true)
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        val t = ownStops(Fake.trip(now))
        TripEngine.setForTest(t, Settings(tankL = 87.0), 87.0, 0.0, false, t.route.pointAt(0.0), Double.NaN)
        shot("map-plan")
    }

    @Test fun drawsEveryState() {
        put(60.0, 118.0); shot("over")
        put(60.0, 108.0); shot("steady")
        put(5.0, 119.0, 87.0); shot("stop")
        put(60.0, 118.0); shot("wide", 1280, 720)
        put(120.0, 104.0); shot("guide-far")
        put(1.7, 52.0); shot("guide-turn")
        put(300.0, 104.0); TripEngine.holdGuide(); shot("held")
        TripEngine.setForTest(null, Settings(tankL = 87.0), 87.0, 0.0, false, LatLon(49.9, -97.1), Double.NaN); shot("empty")
    }

    private fun wide(h: Int = 415) = android.graphics.Rect(0, 70, 545, h)

    /** No fuel stops in the plan, and a warning instead. */
    private fun choose(fuel: Double, km: Double = 60.0, s: Settings = Settings(tankL = 87.0, autoBreaks = false, autoFuel = false), kmh: Double = 112.0) {
        val t = Fake.trip(now)
        TripEngine.setForTest(t, s, 87.0 * fuel / 100, km, true, t.route.pointAt(km), kmh)
    }

    @Test fun warnsAboutFuelInsteadOfPlanningIt() {
        TripEngine.onAlert = null
        choose(80.0)
        val p = TripEngine.plan!!
        assertTrue(p.stops.isEmpty())
        // The fill-up it needs still counts in the arrival, without being a stop.
        assertTrue(p.waits.isNotEmpty())
        assertEquals(p.waits.sumOf { it.minutes }, p.stopMinutes)
        assertNull(Fuel.warning(TripEngine))
        choose(29.0)
        val w = Fuel.warning(TripEngine)!!
        println("FUEL ${w.title} ${w.text} | ${Fuel.verdict(TripEngine)}")
        assertEquals("Fuel 29%", w.title); assertFalse(w.urgent)
        shot("fuel-pill"); shot("fuel-pill-card", safe = wide())
        choose(19.0); assertTrue(Fuel.warning(TripEngine)!!.urgent); shot("fuel-red"); shot("fuel-red-card", safe = wide()) { buttonsUp = true }
        // Both levels are the driver's.
        choose(29.0, s = TripEngine.settings.copy(fuelWarnPct = 25.0)); assertTrue(Fuel.warning(TripEngine).let { it == null || it.text.startsWith("Last") })
        choose(24.0, s = TripEngine.settings.copy(fuelWarnPct = 35.0, reservePct = 25.0)); assertTrue(Fuel.warning(TripEngine)!!.urgent)

        choose(29.0, s = Settings(tankL = 87.0, autoBreaks = false, autoFuel = false))
        val l = Fuel.stations(TripEngine)
        println("STATIONS " + l.map { "${it.place.name} ${it.km.toInt()} ${it.leftPct.toInt()}% ${it.offText()}" })
        assertTrue(l.isNotEmpty() && l.zipWithNext().all { (a, b) -> a.km < b.km && a.leftPct > b.leftPct })
        val was = Fuel.detours
        Fuel.detours = { _, places, _ -> places.map { 2.0 } }
        Fuel.look(TripEngine)
        settle { Fuel.stations(TripEngine).first().addsMin == 2.0 }
        Fuel.detours = was
        shot("fuel", side = CarLayout.Side.FUEL); shot("fuel-card", side = CarLayout.Side.FUEL, safe = wide()); shot("fuel-wide", 1280, 720, CarLayout.Side.FUEL)
        // A chosen station takes the warning away.
        val s = Fuel.stations(TripEngine).first()
        val t = TripEngine.trip!!
        TripEngine.setForTest(t.copy(vias = listOf(Via(s.place.name, s.place.lat, s.place.lon, true, s.km, StopKind.FUEL))), TripEngine.settings, TripEngine.fuelL, 60.0, true, t.route.pointAt(60.0), 112.0)
        assertNull(Fuel.warning(TripEngine))
        assertEquals(1, TripEngine.plan!!.stops.size)
        assertTrue(TripEngine.plan!!.waits.none { it.km < s.km })
        TripEngine.setForTest(t, Settings(tankL = 87.0, autoFuel = false, autoBreaks = false), 20.0, 60.0, true, t.route.pointAt(60.0), 112.0)
        TripEngine.filledUp()
        assertNull(Fuel.warning(TripEngine))
    }

    @Test fun nothingMovesWhenAListOpens() {
        choose(29.0)
        fun draw(side: CarLayout.Side?, safe: android.graphics.Rect): Pair<Bitmap, CarLayout> {
            val b = Bitmap.createBitmap(800, 415, Bitmap.Config.ARGB_8888)
            val l = CarLayout(TripRenderer(TileStore(app) {})).also { it.side = side }
            l.draw(Canvas(b), 800, 415, safe, TripEngine)
            return b to l
        }
        for (safe in listOf(MapScreen.safeArea(800, 415, null, null), wide())) {
            val (plain, l0) = draw(null, safe)
            assertNotNull(l0.pill)
            for (side in CarLayout.Side.entries) {
                val (with, l) = draw(side, safe)
                assertEquals(l0.bar, l.bar)
                // Everything that isn't under the list is the same picture.
                var other = 0
                for (y in 0 until 415 step 3) for (x in 0 until 800 step 3)
                    if (!l.covered(x.toFloat(), y.toFloat()) && l0.pill?.contains(x.toFloat(), y.toFloat()) != true && plain.getPixel(x, y) != with.getPixel(x, y)) other++
                assertTrue("$side in $safe moved $other", other < 40 || safe == wide() && other < 900)
                assertEquals("$side", 0, listOf(l.bar!!).count { b -> l.covered(b.centerX(), b.centerY()) })
            }
        }
    }

    @Test fun aListHasOneButtonAndItsRowsAnswerTaps() {
        choose(29.0)
        val c = TestCarContext.createCarContext(app)
        val m = MapScreen(c)
        val ctl = ScreenController(m).moveToState(Lifecycle.State.RESUMED)
        fun strip() = (m.onGetTemplate() as NavigationTemplate)
        assertEquals(4, strip().actionStrip!!.actions.size)
        for (s in CarLayout.Side.entries) {
            m.open(s)
            // The summary has its own: end the drive, or put it away.
            assertEquals(if (s == CarLayout.Side.START) listOf("End drive", "null") else listOf("Close"), strip().actionStrip!!.actions.map { it.title.toString() })
            assertEquals(1, strip().mapActionStrip!!.actions.size)
        }
        m.open(null)
        assertEquals(4, strip().actionStrip!!.actions.size)
        ctl.moveToState(Lifecycle.State.DESTROYED)

        val l = CarLayout(TripRenderer(TileStore(app) {})).also { it.side = CarLayout.Side.FUEL }
        val b = Bitmap.createBitmap(800, 415, Bitmap.Config.ARGB_8888)
        l.draw(Canvas(b), 800, 415, wide(), TripEngine)
        val hits = (0 until 415 step 4).flatMap { y -> (0 until 545 step 8).mapNotNull { x -> l.tapped(x.toFloat(), y.toFloat()) } }.toSet()
        println("TAPS $hits")
        assertTrue(hits.contains(com.jason.roadtrip.render.Panel.Tap.BUTTON) && hits.any { it is Fuel.Station })
    }

    @Test fun holdsTheArrivalAgainstThePlan() {
        val base = now
        TripEngine.wallClock = { base }
        choose(90.0, 60.0, kmh = 45.0)
        assertTrue(Versus.known)
        assertEquals("On plan", Versus.words(TripEngine)!!.first)
        shot("plan-on")
        val t = TripEngine.trip!!
        val due = TripEngine.plan!!.arrival
        // An hour later it's 40 km on: behind, whatever the road ahead still offers.
        TripEngine.wallClock = { base + 3600 }
        val p = t.route.pointAt(100.0)
        TripEngine.onFix(Location("gps").apply { latitude = p.lat; longitude = p.lon; speed = 31f; elapsedRealtimeNanos = 200_000_000_000_000_000L })
        TripEngine.replan()
        val n = Versus.now(TripEngine)!!
        val w = Versus.words(TripEngine)!!
        println("VERSUS ${n.lateSec} ${n.addedMin} $w km ${TripEngine.kmNow}")
        assertTrue(n.lateSec > 300); assertTrue(w.first.endsWith(" behind"))
        shot("plan-behind"); shot("plan-behind-card", safe = wide())
        // It survives being written down and read again.
        val j = Versus.json()!!.toString()
        Versus.clear(); assertNull(Versus.now(TripEngine))
        Versus.read(org.json.JSONObject(j))
        assertEquals(n.lateSec, Versus.now(TripEngine)!!.lateSec)
        assertEquals(due, Versus.plannedAt(t.dest.lat, t.dest.lon))
        // Twelve minutes at a stop nobody planned shows up on its own.
        for (i in 1..72) Versus.stopped(i * 10.0, 10.0)
        assertEquals(n.addedMin + 12, Versus.now(TripEngine)!!.addedMin)
        println("VERSUS ${Versus.words(TripEngine)}")
        shot("plan-stops"); shot("plan-list", side = CarLayout.Side.STOPS)
        Versus.log(TripEngine, base + 7200)
        assertEquals(12, Versus.drives[0].stoppedMin)
        println("DRIVE " + Versus.last(t.id))
        val d = Versus.drivesJson()
        Versus.readDrives(d); assertEquals(d, Versus.drivesJson())
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.endDrive()
    }

    @Test fun choosingARestStartsTheTimerOver() {
        choose(90.0, 60.0, Settings(tankL = 87.0, breakEveryMin = 60, autoBreaks = false, autoFuel = false, askAgainMin = 10))
        val t = TripEngine.trip!!
        val base = now
        var times = 0
        TripEngine.onAsk = { times++ }
        var i = 0
        fun go(min: Int) = repeat(min * 2) {
            i++
            TripEngine.wallClock = { base + i * 30L }
            val p = t.route.pointAt(60 + i * .5)
            TripEngine.onFix(Location("gps").apply { latitude = p.lat; longitude = p.lon; speed = 16.7f; elapsedRealtimeNanos = 300_000_000_000_000_000L + i * 30_000_000_000L })
        }
        go(62); assertEquals(1, times)
        go(11); assertEquals(2, times)
        shot("rest", side = CarLayout.Side.REST); shot("rest-asked", side = CarLayout.Side.REST) { asked = true }
        shot("rest-card", side = CarLayout.Side.REST, safe = wide()) { asked = true }
        val old = TripEngine.router
        TripEngine.router = { _, _ -> t.route }
        TripEngine.restSoon(TripEngine.restSpots().first().second)
        assertEquals(0.0, TripEngine.sinceBreakSec, 0.0)
        settle { TripEngine.trip!!.vias.any { it.kind == StopKind.BREAK } }
        TripEngine.router = old
        go(20); assertEquals(2, times)
        // Off means off.
        choose(90.0, 60.0, Settings(tankL = 87.0, breakEveryMin = 60, autoBreaks = false, autoFuel = false, askRest = false))
        i = 0
        go(70); assertEquals(2, times)
        TripEngine.onAsk = null
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.endDrive()
    }

    /** Places [km] along the made-up route, a little beside it. */
    private fun beside(km: Double, name: String, type: String = "fast_food", detail: String = "", off: Double = .01) =
        TripEngine.trip!!.route.pointAt(km).let { Place(name, detail, it.lat + off, it.lon).also { p -> p.type = type } }

    @Test fun findsFoodOnTheRoadAhead() {
        val base = now
        TripEngine.wallClock = { base }
        choose(90.0)
        val (f, d, w) = Triple(Hunt.fetch, Hunt.detours, Hunt.pause)
        Hunt.pause = {}
        val asked = ArrayList<List<Pair<Double, Double>>>()
        val l = listOf(beside(30.0, "A&W"), beside(82.0, "A&W", detail = "Saskatchewan Avenue, Portage la Prairie"), beside(204.0, "A&W", off = .03), beside(204.0, "A&W", off = .0301),
            beside(208.0, "A&W", detail = "Victoria Avenue, Brandon"), beside(455.0, "A&W"), beside(300.0, "A&W", off = .3))
        Hunt.fetch = { _, parts, _ -> asked += parts; l }
        Hunt.detours = { _, p, _ -> p.map { q -> if (q.lat == l[4].lat) 9.0 else 3.0 } }
        Hunt.start(TripEngine, Hunt.what("A&W"))
        assertNull(Hunt.hits)
        settle { Hunt.hits != null && !Hunt.measuring }
        // Not the one behind the truck, the one 30 km off the road, or the second dot for the same building.
        assertEquals(listOf(82, 204, 208, 455), Hunt.hits!!.map { Math.round(it.km).toInt() })
        println("HUNT " + Hunt.shown(TripEngine).map { "${it.title()} ${it.km.toInt()} ${it.offText()}" } + " $asked")
        assertEquals(208, Hunt.shown(TripEngine).last().km.let { Math.round(it).toInt() })
        shot("find", side = CarLayout.Side.FIND); shot("find-card", side = CarLayout.Side.FIND, safe = wide())
        // Around 90 minutes from now, the closest to that time comes first.
        repeat(3) { Hunt.next(TripEngine) }
        assertEquals(Hunt.Where.M90, Hunt.where)
        settle { !Hunt.measuring }
        val at90 = Hunt.shown(TripEngine)
        assertEquals(setOf(204, 208), at90.map { Math.round(it.km).toInt() }.toSet())
        shot("find-90", side = CarLayout.Side.FIND)
        assertEquals("In 1 h 30 min", Hunt.label(TripEngine, Hunt.where))
        repeat(2) { Hunt.next(TripEngine) }
        assertEquals("Near Regina", Hunt.label(TripEngine, Hunt.where))
        settle { !Hunt.measuring }
        shot("find-none", side = CarLayout.Side.FIND)
        val old = TripEngine.router
        val r = TripEngine.trip!!.route
        TripEngine.router = { _, _ -> r }
        Hunt.take(TripEngine, at90.first())
        settle { TripEngine.trip!!.vias.any { it.name == "A&W" && it.kind == StopKind.FAST_FOOD } }
        TripEngine.router = old
        // No answer at all.
        Hunt.fetch = { _, _, _ -> throw java.io.IOException("no signal") }
        Hunt.start(TripEngine, Hunt.what("fast food"))
        settle { Hunt.hits != null }
        assertTrue(Hunt.failed)
        shot("find-failed", side = CarLayout.Side.FIND)
        val q = Along.aheadQuery(listOf(listOf(LatLon(50.0, -100.0), LatLon(50.0, -101.0))), "A&W", emptyList())
        println("QUERY $q")
        assertTrue(q.contains("[name~\"(^|[^a-z0-9])A[^a-z0-9]{0,3}(and)?[^a-z0-9]{0,3}W([^a-z0-9]|\$)\",i]") && q.contains("(around:12000,50.0000,-100.0000,50.0000,-101.0000)"))
        fun called(q: String, vararg l: String) = com.jason.roadtrip.net.Search.called(l.map { Place(it, "", 50.0, -100.0) }, q).map { it.name }
        assertEquals(listOf("A&W", "A & W Restaurant", "A and W", "A.W."), called("A&W", "A&W", "A & W Restaurant", "Law Courts", "Prairie Paws", "A and W", "Neepawa Curling Club", "A.W."))
        assertEquals(listOf("McDonald's"), called("mcdonalds", "McDonald's", "Donair House")); assertEquals(listOf("KFC"), called("kfc", "KFC", "Rockfcal"))
        // Knowing the detours doesn't change which ones are listed, so none is left without.
        val many = (0 until 60).map { Hunt.Hit(Place("P$it", "", 50.0, -100.0 - it), 70.0 + it, .1 * (it % 7), "") }
        val first = Hunt.list(TripEngine, many, Hunt.Where.ROAD).toSet()
        many.forEachIndexed { i, h -> if (h in first) h.addsMin = 30.0 - i % 11 }
        assertEquals(first, Hunt.list(TripEngine, many, Hunt.Where.ROAD).toSet())
        Hunt.fetch = f; Hunt.detours = d; Hunt.pause = w
        val names = com.jason.roadtrip.car.HuntScreen.choices().map { it.name }
        println("CHOICES $names"); assertEquals(6, names.size); assertEquals("A&W", names[0])
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.endDrive()
    }

    @Test fun goesPastATownOnTheHighway() {
        choose(90.0, 0.0)
        val t = TripEngine.trip!!
        val old = TripEngine.router
        var sent = emptyList<LatLon>()
        TripEngine.router = { pts, _ -> sent = pts; t.route }
        val p = t.route.pointAt(350.0)
        TripEngine.goPast(Place("Moosomin", "", p.lat + .05, p.lon))
        settle { TripEngine.trip!!.vias.any { it.past } }
        val v = TripEngine.trip!!.vias.single()
        // The point is on the road, not in the town.
        assertTrue(com.jason.roadtrip.core.Geo.km(v.lat, v.lon, p.lat, p.lon) < 2.5)
        assertTrue(t.route.snap(LatLon(v.lat, v.lon)).offKm < .05)
        assertTrue(sent.contains(LatLon(v.lat, v.lon)))
        assertEquals("Moosomin", Hunt.anchor(TripEngine)!!.second)
        assertTrue(TripEngine.turnsAhead().none { it.text == "Arrive at Moosomin" })
        assertEquals(v, Edits.vias(Edits.json(listOf(v))).single())
        // A town the road doesn't come near is refused.
        assertNotNull(TripEngine.goPast(Place("Elsewhere", "", p.lat + 1, p.lon)))
        assertEquals(1, TripEngine.trip!!.vias.size)
        TripEngine.router = old
    }

    @Test fun theTruckMenuChangesTheReminders() {
        val c = TestCarContext.createCarContext(app)
        val was = TripEngine.settings
        for (s in listOf(com.jason.roadtrip.car.MoreScreen(c, {}), com.jason.roadtrip.car.SettingsScreen(c), com.jason.roadtrip.car.RestSettings(c), com.jason.roadtrip.car.FuelSettings(c)))
            assertTrue((s.onGetTemplate() as ListTemplate).singleList!!.items.size in 3..6)
        assertEquals(35, com.jason.roadtrip.car.next(30, listOf(20, 25, 30, 35)))
        assertEquals(20, com.jason.roadtrip.car.next(35, listOf(20, 25, 30, 35)))
        TripEngine.updateSettings(was.copy(fuelWarnPct = 40.0, askRest = false, askAgainMin = 45, autoFuel = false))
        TripEngine.updateSettings(was)
    }

    /** Waits for a background change to land on the main thread. */
    private fun settle(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < end) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        assertTrue("nothing happened", done())
    }

    /** Straight lines through the points, so a test can see where the route was sent. */
    private fun straight(line: List<LatLon>): Route {
        val pts = line.zipWithNext().flatMap { (a, b) -> (0 until 40).map { k -> LatLon(a.lat + (b.lat - a.lat) * k / 40, a.lon + (b.lon - a.lon) * k / 40) } } + line.last()
        val r = Route.build(pts, emptyList())
        return Route(pts, r.cumKm, DoubleArray(pts.size) { r.cumKm[it] / 100 * 3600 })
    }

    private fun faked(f: () -> Unit) {
        val real = TripEngine.router
        val road = TripEngine.onRoad
        TripEngine.router = { line, _ -> straight(line) }
        TripEngine.onRoad = { p, _ -> LatLon(p.lat + .01, p.lon) }
        try { f() } finally {
            TripEngine.router = real
            TripEngine.onRoad = road
        }
    }

    private val regina = Place("Regina", "Saskatchewan, Canada", 50.45, -104.6)
    private val brandon = Via("Brandon", 49.84, -99.95, true)
    private val moosomin = Via("Moosomin", 50.14, -101.67, true, kind = StopKind.FUEL)

    @Test fun savedTripsKeepTheirRoute() = faked {
        TripEngine.setForTest(null, Settings(), 100.0, 0.0, false, LatLon(49.895, -97.138), Double.NaN)
        TripEngine.saved.forEach { TripEngine.deleteTrip(it.id) }
        TripEngine.planTrip(regina, vias = listOf(brandon), edit = true)
        settle { TripEngine.trip != null }
        val id = TripEngine.trip!!.id
        TripEngine.addStop(Place("Moosomin", "", moosomin.lat, moosomin.lon), StopKind.FUEL)
        settle { TripEngine.trip!!.vias.size == 2 }
        assertEquals(1, TripEngine.saved.size)
        assertEquals(listOf("Brandon", "Moosomin"), TripEngine.saved[0].vias.map { it.name })
        TripEngine.renameTrip(id, "Work trip")
        TripEngine.copyTrip(TripEngine.saved[0])
        assertEquals(setOf("Work trip (copy)", "Work trip"), TripEngine.saved.map { it.title }.toSet())
        // Setting off drops stops as they're passed; the saved trip keeps them.
        TripEngine.startDrive()
        TripEngine.removeStop(LatLon(brandon.lat, brandon.lon))
        settle { TripEngine.trip!!.vias.size == 1 }
        assertEquals(2, TripEngine.saved.first { it.id == id }.vias.size)
        TripEngine.clearTrip()
        val copy = TripEngine.saved.first { it.id != id }
        TripEngine.deleteTrip(copy.id)
        assertEquals(1, TripEngine.saved.size)
        TripEngine.putBack(copy, 0)
        assertEquals(copy, TripEngine.saved[0])
        TripEngine.openTrip(TripEngine.saved.first { it.id == id }, edit = true)
        settle { TripEngine.trip != null }
        assertEquals(id, TripEngine.trip!!.id)
        assertEquals(StopKind.FUEL, TripEngine.trip!!.vias[1].kind)
        assertEquals(2, TripEngine.saved.size)
        assertEquals(TripEngine.saved[0], Saved.of(org.json.JSONObject(TripEngine.saved[0].json().toString())))
        TripEngine.clearTrip()
    }

    @Test fun aSavedTripOpensWithoutASignal() = faked {
        val home = LatLon(49.895, -97.138)
        TripEngine.setForTest(null, Settings(), 100.0, 0.0, false, home, Double.NaN)
        TripEngine.saved.forEach { TripEngine.deleteTrip(it.id) }
        TripEngine.planTrip(regina, vias = listOf(brandon, moosomin), edit = true)
        settle { TripEngine.trip != null }
        val pts = TripEngine.trip!!.route.pts.size
        val s = TripEngine.saved.single()
        TripEngine.clearTrip()
        TripEngine.router = { _, _ -> throw java.io.IOException("No signal") }
        fun open(s: Saved) {
            TripEngine.openTrip(s, edit = true)
            assertEquals(s.title, TripEngine.opening)
            settle { TripEngine.opening == null }
        }
        open(s)
        assertEquals(s.id, TripEngine.trip!!.id)
        assertEquals(pts, TripEngine.trip!!.route.pts.size)
        assertEquals(listOf(StopKind.PASS, StopKind.FUEL), TripEngine.trip!!.vias.map { it.kind })
        assertNull(TripEngine.error)
        assertTrue(TripEngine.trip!!.gaps.isEmpty())
        // Far from its start there's still a road, and a word about it.
        TripEngine.clearTrip()
        TripEngine.setForTest(null, Settings(), 100.0, 0.0, false, LatLon(49.97, -98.29), Double.NaN)
        open(s)
        assertTrue(TripEngine.trip!!.gaps.single().contains("starts 83 km from here"))
        // With a signal it's worked out from the phone again.
        TripEngine.clearTrip()
        TripEngine.router = { line, _ -> straight(line) }
        open(s)
        assertEquals(-98.29, TripEngine.trip!!.route.pts.first().lon, 1e-4)
        // A deleted trip that was open stays deleted, and comes back whole.
        TripEngine.deleteTrip(s.id)
        assertNull(TripEngine.trip)
        assertTrue(TripEngine.saved.isEmpty())
        TripEngine.putBack(s, 0)
        TripEngine.router = { _, _ -> throw java.io.IOException("No signal") }
        TripEngine.copyTrip(s)
        open(TripEngine.saved.first { it.id != s.id })
        assertNotNull(TripEngine.trip)
        // Nothing kept and no signal: that's an error, not an old trip.
        TripEngine.clearTrip()
        open(s.copy(id = 5))
        assertNull(TripEngine.trip)
        assertEquals("No signal", TripEngine.error)
        TripEngine.saved.forEach { TripEngine.deleteTrip(it.id) }
        TripEngine.clearTrip()
    }

    @Test fun pickAndStartATripInTheTruck() = faked {
        val c = TestCarContext.createCarContext(app)
        val t = Fake.trip(now)
        val s = Settings(tankL = 87.0, autoBreaks = false, autoFuel = false)
        val home = t.route.pts.first()
        fun keep(t: Trip) {
            TripEngine.setForTest(t, s, 80.0, 0.0, false, home, Double.NaN)
            TripEngine.updateSettings(s)
        }
        TripEngine.setForTest(null, s, 80.0, 0.0, false, home, Double.NaN)
        TripEngine.saved.forEach { TripEngine.deleteTrip(it.id) }
        shot("trips-none")
        keep(Trip(regina, now, t.route, t.pois, t.towns, t.wx, t.wxAt, id = 11))
        keep(Trip(Place("Brandon", "Manitoba, Canada", 49.84, -99.95), now + 40 * 3600, t.route, t.pois, t.towns, t.wx, t.wxAt, id = 12))
        keep(ownStops(t).copy(id = 13))
        TripEngine.renameTrip(13, "Visit in Regina")
        TripEngine.clearTrip()
        assertEquals(listOf(13L, 12L, 11L), TripEngine.saved.map { it.id })
        val ctl = ScreenController(MapScreen(c)).moveToState(Lifecycle.State.STARTED)
        val m = ctl.screen as MapScreen
        fun words() = (m.onGetTemplate() as NavigationTemplate).actionStrip!!.actions.mapNotNull { it.title?.toString() }
        assertEquals(emptyList<String>(), words())
        shot("trips"); shot("trips-card", safe = wide())
        // Its road was kept, so this works with the router off.
        TripEngine.router = { _, _ -> throw java.io.IOException("No signal") }
        TripEngine.openTrip(TripEngine.saved[0])
        shot("trip-opening", side = CarLayout.Side.START)
        assertEquals(listOf("Close"), words().ifEmpty { listOf("Close") })
        settle { TripEngine.opening == null && TripEngine.trip != null }
        assertEquals(5, TripEngine.trip!!.pois.size)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        // The summary comes up by itself.
        assertEquals(listOf("Start"), words())
        shot("start", side = CarLayout.Side.START) { overview = true }; shot("start-card", side = CarLayout.Side.START, safe = wide()) { overview = true }
        com.jason.roadtrip.render.Panel.summary(TripEngine).lines.forEach { println("START ${it.title} | ${it.sub} | ${it.cols}") }
        m.open(null)
        assertEquals(listOf("Start"), words()); shot("ready"); shot("ready-card", safe = wide())
        m.open(CarLayout.Side.TRIPS); shot("trips-open", side = CarLayout.Side.TRIPS)
        assertEquals(listOf("Close"), words())
        m.open(CarLayout.Side.START)
        TripEngine.startDrive()
        // Setting off puts the summary away.
        assertEquals(listOf("Stops"), words())
        m.open(CarLayout.Side.START)
        assertEquals(listOf("End drive"), words())
        assertEquals(6, (com.jason.roadtrip.car.MoreScreen(c, {}).onGetTemplate() as ListTemplate).singleList!!.items.size)
        // Halfway, a pause carries on where it was.
        TripEngine.setForTest(TripEngine.trip, s, 60.0, 200.0, true, t.route.pointAt(200.0), 0.0)
        TripEngine.endDrive()
        m.open(null)
        assertEquals(listOf("Continue"), words())
        TripEngine.openTrip(TripEngine.saved.first { it.id == 13L })
        assertEquals(200.0, TripEngine.kmNow, 0.0)
        ctl.moveToState(Lifecycle.State.DESTROYED)
        TripEngine.clearTrip()
        TripEngine.saved.forEach { TripEngine.deleteTrip(it.id) }
    }

    @Test fun theRouteCanBePulledAndPutBack() = faked {
        TripEngine.setForTest(null, Settings(), 100.0, 0.0, false, LatLon(49.895, -97.138), Double.NaN)
        TripEngine.planTrip(regina, vias = listOf(brandon), edit = true)
        settle { TripEngine.trip != null }
        val first = TripEngine.trip!!.route
        // Grabbed past Brandon, so the new point goes after it, on the road found nearby.
        TripEngine.pull(LatLon(51.0, -102.0), "primary", 5.0, first.totalKm * .7, null)
        assertTrue(TripEngine.changing)
        settle { !TripEngine.changing }
        val v = TripEngine.trip!!.vias
        assertEquals(listOf(true, false), v.map { it.stop })
        assertEquals(51.01, v[1].lat, 1e-9)
        assertTrue(TripEngine.trip!!.route.snap(LatLon(51.01, -102.0)).offKm < .1)
        // A road too far from the finger isn't what was meant.
        TripEngine.pull(LatLon(51.2, -102.0), "primary", .5, v[1].km, v[1])
        settle { !TripEngine.changing }
        assertEquals(51.2, TripEngine.trip!!.vias[1].lat, 1e-9)
        assertEquals(2, TripEngine.trip!!.vias.size)
        TripEngine.startFrom(Place("Portage", "", 49.97, -98.29))
        settle { !TripEngine.changing }
        assertEquals(-98.29, TripEngine.trip!!.route.pts.first().lon, 1e-9)
        assertEquals("Portage", TripEngine.saved[0].start!!.name)
        TripEngine.undo(); TripEngine.undo(); TripEngine.undo()
        assertEquals(first, TripEngine.trip!!.route)
        assertFalse(TripEngine.canUndo)
        assertEquals(1, TripEngine.saved[0].vias.size)
        TripEngine.clearTrip()
    }

    @Test @Config(sdk = [34], qualifiers = "w412dp-h915dp-420dpi")
    fun draggingTheRouteOnThePhone() = faked {
        val a = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
        TripEngine.setForTest(null, Settings(), 100.0, 0.0, false, LatLon(49.895, -97.138), Double.NaN)
        fun snap(name: String): Bitmap {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            val v = a.window.decorView
            val b = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
            v.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, 1 shl 30), android.view.View.MeasureSpec.makeMeasureSpec(2400, 1 shl 30))
            v.layout(0, 0, 1080, 2400)
            v.draw(Canvas(b))
            File("build/shots/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return b
        }
        fun map(v: android.view.View): TripMapView? = v as? TripMapView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { map(g.getChildAt(it)) } }
        TripEngine.planTrip(regina, vias = listOf(brandon, moosomin), edit = true)
        settle { TripEngine.trip != null }
        snap("edit")
        val m = map(a.window.decorView)!!
        val r = TripEngine.trip!!.route
        val ren = TripRenderer(TileStore(app) {}).apply { dp = a.resources.displayMetrics.density }
        val d = ren.dp
        ren.cam.fit(r.pts.filterIndexed { i, _ -> i % (r.pts.size / 400).coerceAtLeast(1) == 0 } + r.pts.last(),
            android.graphics.RectF(34 * d, 34 * d, m.width - 34 * d, m.height - 30 * d), m.width, m.height, ren.tileSize())
        // Finds the finger position of a spot on the route by looking, the way a person would.
        val km = r.totalKm * .85
        val hit = (0 until m.width step 6).flatMap { x -> (0 until m.height step 6).map { x.toFloat() to it.toFloat() } }
            .minByOrNull { ren.away(r.pointAt(km), it.first, it.second, m.width, m.height) }!!
        fun touch(what: Int, x: Float, y: Float) = android.view.MotionEvent.obtain(0, 0, what, x, y, 0).let { m.dispatchTouchEvent(it); it.recycle() }
        touch(android.view.MotionEvent.ACTION_DOWN, hit.first, hit.second)
        touch(android.view.MotionEvent.ACTION_MOVE, hit.first, hit.second - 200)
        snap("edit-drag")
        touch(android.view.MotionEvent.ACTION_UP, hit.first, hit.second - 200)
        settle { !TripEngine.changing }
        assertEquals(listOf(true, true, false), TripEngine.trip!!.vias.map { it.stop })
        assertTrue(TripEngine.trip!!.vias[2].lat > r.pointAt(km).lat + .3)
        snap("edit-after")
        // Choosing another way for the last part replaces the point just dragged there.
        val end = LatLon(regina.lat, regina.lon)
        val mid = LatLon(moosomin.lat, moosomin.lon)
        val all = com.jason.roadtrip.core.Ways.sort(listOf(straight(listOf(mid, end)), straight(listOf(mid, LatLon(49.3, -103.0), end))))
        assertEquals(2, all.size)
        a.ways = MainActivity.Ways(2, "Moosomin to Regina", all, -1)
        a.takeWay(0)
        settle { !TripEngine.changing }
        assertEquals(2, TripEngine.trip!!.vias.size)
        snap("ways")
        a.takeWay(1)
        settle { !TripEngine.changing }
        assertTrue(TripEngine.trip!!.vias[2].lat < 49.7)
        TripEngine.clearTrip()
        TripEngine.renameTrip(TripEngine.saved[0].id, "Client visit")
        a.page = MainActivity.Page.LIST
        snap("saved")
        a.page = MainActivity.Page.NEW
        TripEngine.clearTrip()
        snap("phone-new")
        a.page = MainActivity.Page.TRIP
        val f = Fake.trip(now)
        TripEngine.setForTest(ownStops(f), Settings(), 100.0, 0.0, false, f.route.pts.first(), Double.NaN)
        snap("phone-plan")
    }

    @Test @Config(sdk = [34], qualifiers = "w412dp-h915dp-420dpi")
    fun aSharedRouteStartsAtThePhone() {
        val a = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val home = Fake.route().pts.first()
        TripEngine.setForTest(null, Settings(), 100.0, 0.0, false, home, Double.NaN)
        val asked = java.util.concurrent.LinkedBlockingQueue<List<LatLon>>()
        val real = TripEngine.router
        TripEngine.router = { line, _ -> asked += line; throw java.io.IOException("no network in tests") }
        try {
            fun p(n: String, lat: Double, lon: Double) = com.jason.roadtrip.net.MapsShare.Point(n, LatLon(lat, lon), true)
            // The link's own start is in Ontario, with exact coordinates.
            a.follow(listOf(p("Example Street", 43.2, -79.8), p("Brandon", 49.84, -99.95), p("Regina", 50.45, -104.6)))
            val line = asked.poll(5, java.util.concurrent.TimeUnit.SECONDS)!!
            assertEquals(3, line.size)
            assertEquals(home.lon, line[0].lon, 0.0)
            assertEquals(-104.6, line[2].lon, 0.0)
        } finally {
            TripEngine.router = real
        }
    }

    @Test
    fun phoneScreenDraws() {
        val t = Fake.trip(now)
        val a = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun snap(name: String) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            val v = a.window.decorView
            val b = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
            v.measure(android.view.View.MeasureSpec.makeMeasureSpec(1080, 1 shl 30), android.view.View.MeasureSpec.makeMeasureSpec(2400, 1 shl 30))
            v.layout(0, 0, 1080, 2400)
            v.draw(Canvas(b))
            File("build/shots/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        a.page = MainActivity.Page.TRIP
        TripEngine.setForTest(t, Settings(tankL = 87.0), 87.0, 0.0, false, t.route.pointAt(0.0), Double.NaN)
        snap("phone")
        val v = t.route.pointAt(290.0)
        TripEngine.setForTest(Trip(t.dest, t.departEpoch, t.route, t.pois, t.towns, t.wx, t.wxAt, vias = listOf(Via("Virden", v.lat, v.lon, true, 290.0, kind = StopKind.NIGHT)),
            arriveBy = now + 26 * 3600), Settings(tankL = 87.0), 87.0, 0.0, false, t.route.pointAt(0.0), Double.NaN)
        snap("phone-night")
        shot("night")
        TripEngine.setForTest(ownStops(t), Settings(tankL = 87.0), 70.0, 61.2, true, t.route.pointAt(61.2), 104.0)
        snap("phone-drive"); shot("own")
        TripEngine.setForTest(ownStops(t), Settings(tankL = 87.0), 70.0, 0.0, false, t.route.pointAt(0.0), Double.NaN)
        snap("phone-own")
        fun road(a: Double, b: Double, k: Risk, title: String, more: List<String>, event: Boolean = false) = Road(a, b, k, title, more, "Highway 1", now - 1800, event)
        val rough = t.copy(report = RoadReport(now, listOf(road(0.0, 80.0, Risk.OK, "Bare", emptyList()), road(80.0, 210.0, Risk.CAUTION, "Partly Covered", listOf("Ice", "Swirling Snow")),
            road(210.0, 380.0, Risk.OK, "Bare", emptyList()), road(410.0, 410.0, Risk.SEVERE, "Closure", listOf("Road closed due to blowing snow"), true)), emptyList()))
        TripEngine.setForTest(rough, Settings(tankL = 87.0), 87.0, 20.0, true, t.route.pointAt(20.0), 100.0)
        shot("roads"); snap("phone-roads")
        assertTrue(Ahead.forCar(TripEngine).any { it.title.contains("Road closed") })
        assertTrue(Ahead.forCar(TripEngine).size <= 6)
        AheadScreen(TestCarContext.createCarContext(app)).onGetTemplate()
        TripEngine.setForTest(null, Settings(tankL = 87.0), 87.0, 0.0, false, null, Double.NaN)
        snap("phone-empty")
    }

    private fun ownStops(t: Trip): Trip {
        fun via(name: String, km: Double, k: StopKind) = t.route.pointAt(km).let { Via(name, it.lat, it.lon, true, km, k) }
        return t.copy(vias = listOf(via("Tim Hortons", 80.0, StopKind.FAST_FOOD), via("Brandon Grill", 207.0, StopKind.RESTAURANT), via("Moosomin", 340.0, StopKind.BREAK)))
    }

    private var tick = 0
    private fun fix(p: LatLon, kmh: Double, base: Long, bearing: Float? = null) {
        tick++
        TripEngine.wallClock = { base + tick }
        TripEngine.onFix(Location("gps").apply {
            latitude = p.lat; longitude = p.lon; speed = (kmh / 3.6).toFloat(); accuracy = 5f
            if (bearing != null) this.bearing = bearing
            elapsedRealtimeNanos = 20_000_000_000_000_000L + tick * 1_000_000_000L
        })
    }

    @Test fun turnsAreSpokenOnceInOrder() {
        val base = now
        val t = Fake.trip(base)
        TripEngine.setForTest(t, Settings(tankL = 87.0), 80.0, 58.0, true, t.route.pointAt(58.0), 100.0)
        val said = ArrayList<String>()
        TripEngine.onSay = { said += it; println("  @${TripEngine.kmNow} $it") }
        var km = 58.0
        while (km < 63.5) { km += .0278; fix(t.route.pointAt(km), 100.0, base) }
        assertEquals(1, said.count { it.startsWith("In 2 kilometres, take the exit") })
        assertEquals(1, said.count { it == "Take the exit on the right toward Brandon" })
        assertEquals("Merge onto Trans-Canada Highway", said[said.size - 2])
        assertEquals("Continue for 338 kilometres", said.last())
        assertEquals("$said", 5, said.size)
        // Google Maps taking over makes it quiet until it's asked for again.
        TripEngine.holdGuide()
        assertFalse(TripEngine.guiding)
        TripEngine.setGuide(Guide.VOICE)
        assertTrue(TripEngine.guiding)
        TripEngine.onSay = null
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.endDrive()
    }

    @Test fun aWrongTurnGetsANewRouteFast() {
        val base = now
        val t = ownStops(Fake.trip(base))
        val r = t.route
        TripEngine.setForTest(t, Settings(tankL = 87.0), 80.0, 60.0, true, r.pointAt(60.0), 100.0)
        val asked = ArrayList<List<LatLon>>()
        val old = TripEngine.router
        TripEngine.router = { pts, _ ->
            asked += pts
            Route.build(listOf(pts.first()) + r.pts.filter { r.cumKm[r.pts.indexOf(it)] > 66 }, emptyList()).also { it.turns = r.turns.takeLast(1) }
        }
        var i = 0
        while (asked.isEmpty() && i < 40) {
            i++
            fix(r.pointAt(60.0).let { LatLon(it.lat + i * .00025, it.lon) }, 100.0, base)
            Thread.sleep(15)
        }
        assertTrue("took $i s", i in 7..14)
        for (k in 0..100) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); if (TripEngine.trip!!.route !== r) break; Thread.sleep(20) }
        val n = TripEngine.trip!!
        TripEngine.router = old
        assertTrue(n.route !== r)
        assertEquals("three stops and the end", 5, asked.single().size)
        assertEquals(listOf(StopKind.FAST_FOOD, StopKind.RESTAURANT, StopKind.BREAK), n.vias.map { it.kind })
        assertTrue("stations carried over", n.pois.size == 5)
        assertEquals(t.wx.size, n.wx.size, 2)
        assertEquals(110.0, n.route.limitAt(200.0), 1.0)
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.endDrive()
    }

    private fun assertEquals(a: Int, b: Int, slack: Int) = assertTrue("$a vs $b", Math.abs(a - b) <= slack)

    @Test fun theDashGetsTheNextTurn() {
        put(60.0, 104.0)
        val d = com.jason.roadtrip.car.CarNav.trip()!!
        assertEquals("Take the exit on the right onto Trans-Canada Highway toward Brandon", d.steps.single().cue.toString())
        val s = d.stepTravelEstimates.single()
        assertEquals(2.0, s.remainingDistance!!.displayDistance, .01)
        assertTrue(s.remainingTimeSeconds in 60..80)
        assertEquals("Regina", d.destinations.single().name.toString())
        // Every kind of turn has to be one the library accepts.
        for (m in com.jason.roadtrip.core.Move.entries) {
            val t = Fake.trip(now)
            t.route.turns = listOf(com.jason.roadtrip.core.Turn(70.0, m, "x", "", "x"))
            TripEngine.setForTest(t, Settings(tankL = 87.0), 70.0, 60.0, true, t.route.pointAt(60.0), 100.0)
            com.jason.roadtrip.car.CarNav.trip()!!
        }
    }

    @Test fun theClusterTakesTurnsOnALongStretch() {
        fun step() = com.jason.roadtrip.car.CarNav.trip()!!.let { it.steps.single() to it.stepTravelEstimates.single() }
        val base = 1_700_000_000L / 80 * 80
        fun at(km: Double, sec: Long): Pair<androidx.car.app.navigation.model.Step, androidx.car.app.navigation.model.TravelEstimate> {
            TripEngine.wallClock = { base }
            val t = Fake.trip(base)
            TripEngine.setForTest(t, Settings(tankL = 87.0), 70.0, km, true, t.route.pointAt(km), 100.0)
            TripEngine.wallClock = { base + sec }
            return step()
        }
        val seen = (0L until 48 step 8).map { at(250.0, it) }
        println("CLUSTER " + seen.map { "${it.first.road} ${it.second.remainingDistance}" })
        val stop = TripEngine.plan!!.stops.first { it.km > 251 }
        // The turn is back every other time, with its own arrow and distance.
        for (i in seen.indices step 2) {
            assertEquals("Grant Road", seen[i].first.road.toString())
            assertEquals(150.0, seen[i].second.remainingDistance!!.displayDistance, 1.0)
        }
        val s = seen[1]
        assertTrue(s.first.road.toString(), s.first.road.toString().let { it.startsWith(if (stop.fuel) "Fuel " else "Stop ") && it.length <= 26 && (it.contains("AM") || it.contains("PM")) })
        assertEquals(stop.km - 250.0, s.second.remainingDistance!!.displayDistance, 1.0)
        assertEquals(androidx.car.app.navigation.model.Maneuver.TYPE_STRAIGHT, s.first.maneuver!!.type)
        assertTrue(seen.any { it.first.road.toString() == "Blowing snow risk in" })
        // Close to the turn there's nothing but the turn.
        for (sec in 0L until 80) for (km in listOf(390.5, 395.0, 399.5)) assertEquals("Grant Road", at(km, sec).first.road.toString())
        TripEngine.showOnCluster(false)
        for (sec in 0L until 80) assertEquals("Grant Road", at(250.0, sec).first.road.toString())
        TripEngine.showOnCluster(true)
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.endDrive()
    }

    @Test fun templatesAreAcceptedByTheLibrary() {
        put(60.0, 118.0)
        val c = TestCarContext.createCarContext(app)
        for (make in listOf({ MapScreen(c) }, { AheadScreen(c) }, { FindScreen(c) }, { MenuScreen(c) }, { com.jason.roadtrip.car.MoreScreen(c, {}) },
            { SpotScreen(c, StopKind.RESTAURANT) }, { SpotScreen(c, StopKind.NIGHT) })) {
            val s = ScreenController(make()).moveToState(Lifecycle.State.STARTED)
            s.screen.onGetTemplate()
        }
        // A host new enough to know about buttons that stay.
        androidx.car.app.CarContext::class.java.declaredMethods.first { it.name == "updateHandshakeInfo" }.apply { isAccessible = true }
            .invoke(c, androidx.car.app.HandshakeInfo("host", 7))
        val kept = (MapScreen(c).onGetTemplate() as NavigationTemplate).actionStrip!!.actions
        assertTrue(kept.isNotEmpty() && kept.all { it.flags and androidx.car.app.model.Action.FLAG_IS_PERSISTENT != 0 })
        val l = AheadScreen(c).onGetTemplate() as ListTemplate
        assertTrue(l.singleList!!.items.size in 3..6)
        TripEngine.setForTest(ownStops(Fake.trip(now)), Settings(tankL = 87.0), 60.0, 0.0, false, null, Double.NaN)
        val food = Ahead.all(TripEngine).first { it.own == StopKind.FAST_FOOD }
        assertEquals(4, (com.jason.roadtrip.car.OwnScreen(c, food).onGetTemplate() as ListTemplate).singleList!!.items.size)
        AheadScreen(c).onGetTemplate()
        TripEngine.hunted("Playground")
        val names = (com.jason.roadtrip.car.NamedScreen(c, Ahead.Spot(80.0, "Portage la Prairie", "", ""), food.nav).onGetTemplate() as androidx.car.app.model.SearchTemplate).itemList!!.items
        assertEquals(6, names.size)
        assertEquals("Playground", (names[0] as androidx.car.app.model.Row).title.toString())
        TripEngine.setForTest(null, Settings(tankL = 87.0), 87.0, 0.0, false, null, Double.NaN)
        assertTrue(MapScreen(c).onGetTemplate() is NavigationTemplate)
        AheadScreen(c).onGetTemplate()
    }

    /** Drives the whole route at 118 km/h. A [good] driver makes the planned stops; the other never stops. */
    private fun drive(good: Boolean): List<String> {
        val t = Fake.trip(now)
        val r = t.route
        TripEngine.setForTest(t, Settings(tankL = 87.0), 87.0, 0.0, true, r.pointAt(0.0), Double.NaN)
        TripEngine.startDrive()
        val alerts = ArrayList<String>()
        TripEngine.onAlert = { alerts += it.title; println("  @${TripEngine.kmNow.toInt()} ${it.title} | ${it.text}") }
        val base = now
        var i = 0
        fun fix(km: Double, mps: Float) {
            i++
            TripEngine.wallClock = { base + i * 25L }
            val p = r.pointAt(km)
            TripEngine.onFix(Location("gps").apply {
                latitude = p.lat; longitude = p.lon; speed = mps
                elapsedRealtimeNanos = 1_000_000_000_000L + i * 25_000_000_000L
            })
        }
        var km = 0.0
        while (km < r.totalKm - .2 && TripEngine.driving) {
            val next = TripEngine.plan!!.stops.firstOrNull { it.km > km }
            km += .82
            fix(km, 32.8f)
            if (good && next != null && next.km <= km) {
                if (next.fuel) TripEngine.filledUp()
                repeat(30) { fix(km, 0f) }
            }
        }
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.onAlert = null
        println("DRIVE good=$good $alerts fuel ${TripEngine.fuelPct()} gained ${TripEngine.gainedSec}")
        assertFalse("never arrived", TripEngine.driving)
        return alerts
    }

    @Test fun plannedStopsGetOneReminderEach() {
        val a = drive(good = true)
        assertTrue(a.any { it.startsWith("Fuel in") })
        assertTrue(a.any { it.startsWith("Break in") })
        assertTrue(a.any { it == "Heavy snow ahead" })
        assertFalse(a.contains("Time for a break"))
        assertTrue("nagging: $a", a.size <= 6)
        assertTrue(TripEngine.fuelPct()!! > 20)
        assertTrue(TripEngine.gainedSec > 60)
    }

    @Test fun theTruckReportsItsFuelThroughHomeAssistant() {
        val f = Fake.trip(now)
        val r = f.route
        fun send(pct: Any, at: Any) = FuelReceiver().onReceive(app, android.content.Intent(FuelReceiver.ACTION).apply {
            when (pct) { is Int -> putExtra("pct", pct); else -> putExtra("pct", pct.toString()) }
            when (at) { is Long -> putExtra("at", at); else -> putExtra("at", at.toString()) }
        })
        val base = now
        TripEngine.setForTest(f, Settings(tankL = 87.0), 87.0, 0.0, true, r.pointAt(0.0), Double.NaN)
        send(50, base - 60)
        assertEquals(50.0, TripEngine.fuelPct()!!, .1)
        assertEquals(base - 60, TripEngine.truckAt)
        send("80", (base - 600).toString()) // older than the last one
        assertEquals(50.0, TripEngine.fuelPct()!!, .1)
        send("nonsense", base)
        send(140, base)
        assertEquals(50.0, TripEngine.fuelPct()!!, .1)
        // A reading taken 40 km ago arrives now: what was burned since comes off it.
        for (i in 0..50) {
            TripEngine.wallClock = { base + i * 30L }
            val p = r.pointAt(i * .8)
            TripEngine.onFix(Location("gps").apply {
                latitude = p.lat; longitude = p.lon; speed = 26.7f
                elapsedRealtimeNanos = 20_000_000_000_000_000L + i * 30_000_000_000L
            })
        }
        val est = TripEngine.fuelPct()!!
        assertTrue(est in 42.0..47.0)
        send("50.0", base + 1)
        assertEquals(est, TripEngine.fuelPct()!!, .5)
        // Filling up by hand beats a reading from before it.
        TripEngine.filledUp()
        send(40, base + 100)
        assertEquals(100.0, TripEngine.fuelPct()!!, .1)
        // Planning for another day doesn't start from today's level, until that day comes.
        val t = Fake.trip(now)
        TripEngine.setForTest(Trip(t.dest, now + 5 * 86400, t.route, t.pois, t.towns, t.wx, t.wxAt), Settings(tankL = 87.0), 87.0, 0.0, false, r.pointAt(0.0), Double.NaN)
        send(16, now)
        assertEquals(100.0, TripEngine.fuelPct()!!, .1)
        TripEngine.setDepart(now + 3600)
        assertEquals(16.0, TripEngine.fuelPct()!!, .1)
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
    }

    @Test fun aSkippedStopStaysSkippedOnTheRoad() {
        val f = Fake.trip(now)
        val r = f.route
        TripEngine.setForTest(f, Settings(tankL = 87.0), 87.0, 0.0, true, r.pointAt(0.0), Double.NaN)
        val first = TripEngine.plan!!.stops.first { it.rest }
        val c = TestCarContext.createCarContext(app)
        val item = Ahead.all(TripEngine).first { it.stop === first }
        val rows = (StopScreen(c, item).onGetTemplate() as ListTemplate).singleList!!.items
        assertEquals(4, rows.size)
        TripEngine.skip(first)
        val alerts = ArrayList<String>()
        TripEngine.onAlert = { alerts += it.title }
        val base = now
        var i = 0
        var km = 0.0
        while (km < first.km + 60) {
            i++
            km += .82
            TripEngine.wallClock = { base + i * 25L }
            val p = r.pointAt(km)
            TripEngine.onFix(Location("gps").apply {
                latitude = p.lat; longitude = p.lon; speed = 32.8f
                elapsedRealtimeNanos = 30_000_000_000_000_000L + i * 25_000_000_000L
            })
        }
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.onAlert = null
        assertTrue("$alerts", alerts.none { it.startsWith("Break in") || it == "Time for a break" })
        assertTrue(TripEngine.sinceBreakSec < 3600)
        TripEngine.endDrive()
    }

    @Test fun parkingForTheNightPausesTheDriveAndMorningCarriesOn() {
        // 11:30 PM local: the wait runs past 1 AM, which must not push the start to the next day.
        val off = Fake.trip(now).offsetAt(290.0, TripEngine.now())
        val base = Math.floorDiv(now + off, 86400L) * 86400 - off + 23 * 3600 + 1800
        TripEngine.wallClock = { base }
        val f = Fake.trip(base)
        val r = f.route
        val at = r.pointAt(290.0)
        val hotel = r.pointAt(291.0) // parked a little past the spot
        val t = Trip(f.dest, f.departEpoch, r, f.pois, f.towns, f.wx, f.wxAt, vias = listOf(Via("Virden", at.lat, at.lon, true, 290.0, kind = StopKind.NIGHT)))
        TripEngine.setForTest(t, Settings(tankL = 87.0), 60.0, 288.0, true, r.pointAt(288.0), 60.0)
        val go = TripEngine.plan!!.stops.single { it.night }.let { it.eta + it.minutes * 60L }
        var i = 0
        while (TripEngine.driving && i < 400) {
            i++
            TripEngine.wallClock = { base + i * 25L }
            TripEngine.onFix(Location("gps").apply {
                latitude = hotel.lat; longitude = hotel.lon; speed = 0f
                elapsedRealtimeNanos = 9_000_000_000_000_000L + i * 25_000_000_000L
            })
        }
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        assertFalse(TripEngine.driving)
        assertTrue("paused after ${i * 25 / 60} min", i * 25 in 5300..5600)
        assertEquals(291.0, TripEngine.kmNow, .5)
        assertTrue(Math.abs(TripEngine.trip!!.departEpoch - go) < 700)
        assertTrue(TripEngine.plan!!.stops.none { it.night })
        TripEngine.startDrive()
        assertEquals(291.0, TripEngine.kmNow, .5)
        TripEngine.endDrive()
    }

    @Test fun skippingStopsKeepsWarningWithoutNagging() {
        val a = drive(good = false)
        assertTrue(a.contains("Time for a break"))
        assertTrue(a.count { it.startsWith("Fuel in") } >= 3)
        assertTrue("nagging: $a", a.size <= 12)
        assertTrue(TripEngine.fuelPct()!! < 5)
    }

    @Test fun listsReadWell() {
        put(60.0, 118.0)
        Ahead.forPhone(TripEngine).forEach { println("PHONE ${it.title} | ${it.detail}") }
        Ahead.forCar(TripEngine).forEach { println("CAR ${it.title} | ${it.detail}") }
        assertEquals(Ahead.Kind.ARRIVE, Ahead.forCar(TripEngine).last().kind)
    }
}

package com.jason.roadtrip

import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.location.Location
import com.jason.roadtrip.car.CarNav
import com.jason.roadtrip.car.MapScreen
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.core.Way
import com.jason.roadtrip.render.CarLayout
import com.jason.roadtrip.render.TileStore
import com.jason.roadtrip.render.TripRenderer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** Following Google Maps, with made-up notifications in the forms other projects have reported. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GmapsTest {
    private companion object { var tick = 100_000L }

    private val app get() = RuntimeEnvironment.getApplication()
    private val base = System.currentTimeMillis() / 1000
    private val router = TripEngine.router
    private val ways = Gmaps.ways

    @Before fun start() {
        TripEngine.init(app)
        Gmaps.use(true)
        TripEngine.wallClock = { base + tick }
    }

    @After fun stop() {
        Gmaps.gone()
        Gmaps.use(false)
        Gmaps.ways = ways
        TripEngine.router = router
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        TripEngine.setForTest(null, Settings(), 100.0, 0.0, false, null, Double.NaN)
    }

    private fun maps(title: String, text: String, sub: String) = Notification.Builder(app, "x").setSmallIcon(R.drawable.ic_nav)
        .setContentTitle(title).setContentText(text).setSubText(sub).setOngoing(true).setCategory(Notification.CATEGORY_NAVIGATION)
        .setLargeIcon(Icon.createWithBitmap(Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888).also { it.eraseColor(-1) })).build()

    private fun settle(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 8000
        while (!done() && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        assertTrue("timed out: ${TripEngine.busy} ${TripEngine.error} ${Gmaps.note} ${TripEngine.trip?.route?.totalKm} live ${Gmaps.live}", done())
    }

    @Test fun readsWhatMapsWrites() {
        Gmaps.parse(listOf("350 m", "Portage Ave toward Main St", "2 hr 14 min · 214 km · 3:07 p.m. ETA"), 5)!!.let {
            assertEquals("350 m", it.turnIn); assertEquals("Portage Ave toward Main St", it.turn)
            assertEquals(214.0, it.leftKm!!, 0.0); assertEquals(8040.0, it.leftSec!!, 0.0)
        }
        Gmaps.parse(listOf("1.2 km - Turn left onto MB-1", "23 hr 33 min · 1,309 km · 15:07 ETA"), 5)!!.let {
            assertEquals("1.2 km", it.turnIn); assertEquals("Turn left onto MB-1", it.turn); assertEquals(1309.0, it.leftKm!!, 0.0)
        }
        Gmaps.parse(listOf("Continue on Trans-Canada Hwy/MB-1", "12 min\u00a0· 9,5\u00a0km · 15:07 ETA"), 5)!!.let {
            assertEquals("", it.turnIn); assertEquals(9.5, it.leftKm!!, 1e-9); assertEquals(720.0, it.leftSec!!, 0.0)
        }
        // A road number or a time isn't a distance, and other messages from Maps aren't directions.
        assertNull(Gmaps.km("Exit 1 on MB-1 at 15:07"))
        assertNull(Gmaps.seconds("15:07 ETA"))
        assertNull(Gmaps.parse(listOf("How was the restaurant?", "Leave a review"), 5))
    }

    @Test fun followsMapsTimeAndStaysQuiet() {
        val t = Fake.trip(base + tick)
        TripEngine.setForTest(t, Settings(tankL = 87.0), 87.0, 60.0, true, t.route.pointAt(60.0), 100.0)
        val before = TripEngine.plan!!.arrival
        val left = t.route.totalKm - 60
        val usual = t.route.totalSec - t.route.secAt(60.0)
        val m = (usual * 1.2 / 60).toInt()
        Gmaps.posted(app, maps("350 m", "Turn right onto Portage Ave", "${m / 60} hr ${m % 60} min · ${Math.round(left)} km · 3:07 p.m. ETA"))
        assertTrue(Gmaps.live)
        // Android Auto must never hear that this app is navigating, or it would stop Google Maps.
        assertFalse(TripEngine.guiding)
        assertNull(Gmaps.note)
        val slow = Gmaps.timed(t.route)
        assertEquals(usual * 1.2, slow.totalSec - slow.secAt(60.0), 90.0)
        val said = ArrayList<String>()
        TripEngine.onSay = { said += it }
        repeat(80) { drive(t.route, 60.1 + it * .03) }
        TripEngine.onSay = null
        assertEquals(emptyList<String>(), said)
        val later = TripEngine.plan!!.arrival - before
        println("GMAPS arrival moved ${later / 60} min for ${(usual * .2 / 60).toInt()} min of traffic")
        assertTrue("$later", later > usual * .15)
        for ((w, h, nm) in listOf(Triple(800, 415, "gmaps"), Triple(1280, 720, "gmaps-wide"))) {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            CarLayout(TripRenderer(TileStore(app) {})).draw(Canvas(b), w, h, MapScreen.safeArea(w, h, null, null), TripEngine)
            File("build/shots/$nm.png").apply { parentFile!!.mkdirs() }.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        Gmaps.gone()
        assertFalse(Gmaps.live)
        assertSame(t.route, Gmaps.timed(t.route))
    }

    private fun drive(r: Route, km: Double) {
        tick++
        val p = r.pointAt(km)
        TripEngine.onFix(Location("gps").apply {
            latitude = p.lat; longitude = p.lon; speed = 29f; accuracy = 5f; bearing = 270f
            elapsedRealtimeNanos = 20_000_000_000_000_000L + tick * 1_000_000_000L
        })
    }

    @Test fun movesToTheWayMapsIsGoing() {
        val t = Fake.trip(base + tick)
        val r = t.route
        TripEngine.setForTest(t, Settings(tankL = 87.0), 87.0, 60.0, true, r.pointAt(60.0), 100.0)
        val a = r.pointAt(60.0); val z = r.pts.last()
        fun way(bend: Double) = Route.build((0..200).map { i -> val k = i / 200.0
            LatLon(a.lat + k * (z.lat - a.lat) + bend * Math.sin(Math.PI * k), a.lon + k * (z.lon - a.lon)) }, emptyList())
        val usual = way(.05); val north = way(1.2)
        var looks = 0
        Gmaps.ways = { _, _ -> looks++; listOf(usual, north) }
        val asked = ArrayList<List<LatLon>>()
        TripEngine.router = { p, _ -> asked += p; if (p.size > 2) north else usual }
        fun say(left: Double) = Gmaps.posted(app, maps("8 km", "Continue", "5 hr 2 min · ${Math.round(left)} km · 3:07 p.m. ETA"))
        say(north.totalKm)
        assertNull("not on the first sign", Gmaps.note)
        tick += 60; say(north.totalKm); assertEquals(0, looks)
        tick += 60; say(north.totalKm)
        settle { TripEngine.trip!!.route === north }
        assertEquals(1, looks)
        assertEquals(3, asked.single().size)
        tick += 5; say(north.totalKm)
        assertNull(Gmaps.note)
        // Nothing that long: say so, leave the route alone, and don't keep asking.
        repeat(6) { tick += 60; say(north.totalKm * .6) }
        Thread.sleep(200); ShadowLooper.idleMainLooper()
        assertSame(north, TripEngine.trip!!.route)
        assertEquals("Google Maps is taking another way", Gmaps.note)
        assertTrue("$looks", looks <= 2)
    }

    @Test fun onlyPicksAClearMatch() {
        fun w(km: Double) = Way(Route.build(listOf(LatLon(50.0, -100.0), LatLon(50.0 + km / 111.195, -100.0)), emptyList()), "", emptyList())
        val l = listOf(w(300.0), w(330.0), w(332.0))
        assertSame(l[0], Gmaps.pick(l, 301.0))
        assertNull(Gmaps.pick(l, 331.0))
        assertNull(Gmaps.pick(l, 400.0))
    }

    @Test fun showsNavigationToAStop() {
        val t = Fake.trip(base + tick)
        val s = t.route.pointAt(207.0)
        TripEngine.setForTest(t.copy(vias = listOf(Via("Brandon Grill", s.lat, s.lon, true, 207.0))), Settings(tankL = 87.0), 87.0, 60.0, true, t.route.pointAt(60.0), 100.0)
        repeat(4) { tick += 60; Gmaps.posted(app, maps("350 m", "Turn right", "1 hr 28 min · 147 km · 3:07 p.m. ETA")) }
        assertNull(Gmaps.note)
        assertNotNull(Gmaps.report(app))
        assertNotNull(CarNav.trip())
    }
}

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
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.render.CarLayout
import com.jason.roadtrip.render.TileStore
import com.jason.roadtrip.render.TripRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        TripEngine.setForTest(t, Settings(), fuel, km, true, t.route.pointAt(km), kmh)
    }

    private fun shot(name: String, w: Int = 800, h: Int = 415) {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        CarLayout(TripRenderer(TileStore(app) {})).draw(Canvas(b), w, h, MapScreen.safeArea(w, h, null, null), TripEngine)
        val f = File("build/shots/$name.png")
        f.parentFile!!.mkdirs()
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun drawsEveryState() {
        put(60.0, 118.0); shot("over")
        put(60.0, 108.0); shot("steady")
        put(5.0, 119.0, 87.0); shot("stop")
        put(60.0, 118.0); shot("wide", 1280, 720)
        TripEngine.setForTest(null, Settings(), 87.0, 0.0, false, LatLon(49.9, -97.1), Double.NaN); shot("empty")
    }

    @Test @Config(sdk = [34], qualifiers = "w412dp-h915dp-420dpi")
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
        TripEngine.setForTest(t, Settings(), 87.0, 0.0, false, t.route.pointAt(0.0), Double.NaN)
        snap("phone")
        val v = t.route.pointAt(290.0)
        TripEngine.setForTest(Trip(t.dest, t.departEpoch, t.route, t.pois, t.towns, t.wx, t.wxAt, vias = listOf(Via("Virden", v.lat, v.lon, true, 290.0, night = true)),
            arriveBy = now + 26 * 3600), Settings(), 87.0, 0.0, false, t.route.pointAt(0.0), Double.NaN)
        snap("phone-night")
        shot("night")
        TripEngine.setForTest(null, Settings(), 87.0, 0.0, false, null, Double.NaN)
        snap("phone-empty")
    }

    @Test fun templatesAreAcceptedByTheLibrary() {
        put(60.0, 118.0)
        val c = TestCarContext.createCarContext(app)
        for (make in listOf({ MapScreen(c) }, { AheadScreen(c) }, { FindScreen(c) })) {
            val s = ScreenController(make()).moveToState(Lifecycle.State.STARTED)
            s.screen.onGetTemplate()
        }
        val l = AheadScreen(c).onGetTemplate() as ListTemplate
        assertTrue(l.singleList!!.items.size in 3..6)
        TripEngine.setForTest(null, Settings(), 87.0, 0.0, false, null, Double.NaN)
        assertTrue(MapScreen(c).onGetTemplate() is NavigationTemplate)
        AheadScreen(c).onGetTemplate()
    }

    /** Drives the whole route at 118 km/h. A [good] driver makes the planned stops; the other never stops. */
    private fun drive(good: Boolean): List<String> {
        val t = Fake.trip(now)
        val r = t.route
        TripEngine.setForTest(t, Settings(), 87.0, 0.0, true, r.pointAt(0.0), Double.NaN)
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

    @Test fun parkingForTheNightPausesTheDriveAndMorningCarriesOn() {
        // 11:30 PM local: the wait runs past 1 AM, which must not push the start to the next day.
        val off = Fake.trip(now).offsetAt(290.0)
        val base = Math.floorDiv(now + off, 86400L) * 86400 - off + 23 * 3600 + 1800
        TripEngine.wallClock = { base }
        val f = Fake.trip(base)
        val r = f.route
        val at = r.pointAt(290.0)
        val hotel = r.pointAt(291.0) // parked a little past the spot
        val t = Trip(f.dest, f.departEpoch, r, f.pois, f.towns, f.wx, f.wxAt, vias = listOf(Via("Virden", at.lat, at.lon, true, 290.0, night = true)))
        TripEngine.setForTest(t, Settings(), 60.0, 288.0, true, r.pointAt(288.0), 60.0)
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

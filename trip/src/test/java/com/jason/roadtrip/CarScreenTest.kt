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

    @Test fun aDriveRaisesRemindersAndArrives() {
        val t = Fake.trip(now)
        val r = t.route
        TripEngine.setForTest(t, Settings(), 87.0, 0.0, true, r.pointAt(0.0), Double.NaN)
        val alerts = ArrayList<String>()
        TripEngine.onAlert = { alerts += it.title; println("@${TripEngine.kmNow.toInt()} ${it.title} | ${it.text}") }
        var km = 0.0
        var clock = 1_000_000_000_000L
        val base = System.currentTimeMillis()
        var i = 0
        while (km < r.totalKm - .2 && TripEngine.driving) {
            km += .82
            clock += 25_000_000_000L
            i++
            TripEngine.wallClock = { base / 1000 + i * 25L }
            val p = r.pointAt(km)
            TripEngine.onFix(Location("gps").apply {
                latitude = p.lat; longitude = p.lon; speed = 32.8f; time = base + i * 25_000L
                elapsedRealtimeNanos = clock
            })
        }
        println("ALERTS $alerts")
        println("fuel ${TripEngine.fuelPct()} gained ${TripEngine.gainedSec} burned ${TripEngine.burnedL}")
        TripEngine.wallClock = { System.currentTimeMillis() / 1000 }
        assertFalse(TripEngine.driving)
        assertTrue(alerts.any { it.startsWith("Fuel in") })
        assertTrue(alerts.any { it.startsWith("Break in") })
        assertTrue(alerts.any { it.endsWith("ahead") })
        assertTrue("nagging: $alerts", alerts.size <= 14)
        assertTrue(TripEngine.gainedSec > 60)
        assertTrue(TripEngine.fuelPct()!! < 15)
        TripEngine.onAlert = null
    }

    @Test fun listsReadWell() {
        put(60.0, 118.0)
        Ahead.forPhone(TripEngine).forEach { println("PHONE ${it.title} | ${it.detail}") }
        Ahead.forCar(TripEngine).forEach { println("CAR ${it.title} | ${it.detail}") }
        assertEquals(Ahead.Kind.ARRIVE, Ahead.forCar(TripEngine).last().kind)
    }
}

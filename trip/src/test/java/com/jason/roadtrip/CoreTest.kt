package com.jason.roadtrip

import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Pace
import com.jason.roadtrip.core.Planner
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.core.WxPoint
import com.jason.roadtrip.net.Along
import com.jason.roadtrip.net.Forecast
import com.jason.roadtrip.net.MapsShare
import com.jason.roadtrip.net.Router
import com.jason.roadtrip.net.Search
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CoreTest {
    private val now = 1_800_000_000L
    private val s = Settings(tankL = 87.0, per100 = 13.0, reservePct = 20.0)

    private fun straight(km: Double, limit: Double = 100.0): Route {
        val pts = (0..1000).map { LatLon(50.0 + it * km / 1000 / 111.195, -100.0) }
        val r = Route.build(pts, emptyList())
        return Route(pts, r.cumKm, DoubleArray(pts.size) { r.cumKm[it] / limit * 3600 }).also { it.limit.fill(limit) }
    }

    @Test fun polylineRoundTrip() {
        val p = listOf(LatLon(49.895123, -97.138456), LatLon(50.0, -98.0), LatLon(-33.5, 151.2))
        val q = Geo.decodePolyline(Geo.encodePolyline(p))
        p.zip(q).forEach { (a, b) -> assertEquals(a.lat, b.lat, 1e-6); assertEquals(a.lon, b.lon, 1e-6) }
    }

    @Test fun snapFindsThePlaceOnTheRoad() {
        val r = straight(300.0)
        val p = r.pointAt(123.4)
        val x = r.snap(LatLon(p.lat, p.lon + .01))
        assertEquals(123.4, x.km, .1)
        assertEquals(.71, x.offKm, .05)
    }

    @Test fun speedCostMatchesNRCan() {
        assertEquals(1.0, Settings.speedFactor(100.0), 1e-9)
        assertEquals(1.2, Settings.speedFactor(120.0), 1e-9)
    }

    @Test fun paceArithmetic() {
        val r = straight(300.0)
        // 300 km at 100 = 180 min, at 120 = 150 min; 39 L becomes 46.8 L.
        val p = Pace.of(r, 0.0, 120.0, 100.0, 87.0, s)!!
        assertEquals(30.0, p.minutes, .1)
        assertEquals(7.8, p.litres, .05)
        assertEquals(20, p.overKmh)
        assertEquals(0, p.extraStops)
        assertFalse(p.whatIf)
    }

    @Test fun paceCountsTheExtraFuelStop() {
        // 520 km at 100 uses 67.6 L of the 69.6 L above the reserve. At 110 it needs one more stop.
        val p = Pace.of(straight(520.0), 0.0, 110.0, 100.0, 87.0, s)!!
        assertEquals(1, p.extraStops)
        assertEquals(p.minutes - 10, p.netMinutes, 1e-9)
    }

    @Test fun paceIsQuietInTownAndWhenSlow() {
        assertNull(Pace.of(straight(100.0), 0.0, 60.0, 50.0, 87.0, s))
        assertNull(Pace.of(straight(100.0), 0.0, 70.0, 100.0, 87.0, s))
        assertTrue(Pace.of(straight(100.0), 0.0, 100.0, 100.0, 87.0, s)!!.whatIf)
    }

    @Test fun shortDriveNeedsNoStops() {
        assertTrue(Planner.plan(straight(120.0), emptyList(), emptyList(), 0.0, now, 87.0, 0.0, s).stops.isEmpty())
    }

    @Test fun stopsNeverBreakTheReserve() {
        val r = straight(1500.0)
        val pois = (1..29).map { Fake.poi(r, it * 50.0, "S$it") }
        val p = Planner.plan(r, pois, emptyList(), 0.0, now, 87.0, 0.0, s)
        assertTrue(p.stops.any { it.fuel })
        var fuel = 87.0
        var at = 0.0
        for (x in p.stops) {
            fuel -= (x.km - at) * .13
            assertTrue("arrive with ${fuel}L at ${x.km}", fuel >= s.reserveL - .01)
            if (x.fuel) fuel = 87.0
            at = x.km
        }
        assertTrue(fuel - (1500 - at) * .13 >= s.reserveL - .01)
        // Never more than the break interval between rests.
        var rest = 0.0
        for (x in p.stops.filter { it.rest }) {
            assertTrue(r.secAt(x.km) - rest <= 120 * 60 + 600)
            rest = r.secAt(x.km)
        }
        assertEquals(now + 15 * 3600 + p.stopMinutes * 60L, p.arrival.toDouble().toLong(), 5)
    }

    private fun assertEquals(a: Long, b: Long, d: Long) = assertTrue("$a vs $b", Math.abs(a - b) <= d)

    @Test fun warnsAboutAGapWithNoFuel() {
        val r = straight(900.0)
        val p = Planner.plan(r, listOf(Fake.poi(r, 100.0, "Last")), emptyList(), 0.0, now, 87.0, 0.0, s.copy(breakEveryMin = 600))
        assertTrue(p.warnings.toString(), p.warnings.isNotEmpty())
        assertTrue(p.stops.any { it.fuel && !it.real })
    }

    @Test fun lowTankStartsWithFuel() {
        val r = straight(400.0)
        val p = Planner.plan(r, listOf(Fake.poi(r, 30.0, "Near"), Fake.poi(r, 200.0, "Far")), emptyList(), 0.0, now, 20.0, 0.0, s)
        assertEquals("Near", p.stops.first().name)
    }

    @Test fun hazards() {
        assertEquals(Risk.SEVERE, Fake.wx(66, -1.0).risk)
        assertEquals("Blowing snow risk", Fake.wx(3, -15.0, 55.0).label)
        assertEquals(Risk.OK, Fake.wx(0, -15.0).risk)
        assertEquals("−9°", Fake.wx(0, -9.2).temp)
        assertEquals("0°", Fake.wx(0, -.2).temp)
    }

    @Test fun forecastBeyondRangeIsNull() {
        val w = WxPoint(0.0, "x", 0, longArrayOf(now, now + 3600), listOf(Fake.wx(0, 1.0), Fake.wx(3, 2.0)))
        assertEquals(3, w.at(now + 2400)!!.code)
        assertNull(w.at(now + 86400))
    }

    @Test fun parsesForecastWithGaps() {
        val one = """{"utc_offset_seconds":-21600,"hourly":{"time":[100,3700],"temperature_2m":[-5.5,null],"weather_code":[73,null],"visibility":[null,null],"snowfall":[0.4,0],"wind_gusts_10m":[41,40],"is_day":[0,1]}}"""
        val p = Forecast.parse("[$one,$one]", listOf(0.0, 50.0), listOf("A", "B"))
        assertEquals(2, p.size)
        assertEquals(-5.5, p[1].hours[0]!!.tempC, 0.0)
        assertNull(p[1].hours[1])
        assertEquals(1, Forecast.parse(one, listOf(0.0), listOf("A")).size)
    }

    @Test fun parsesRoutesAndLimits() {
        val pts = (0..10).map { LatLon(50.0 + it * .01, -97.0) }
        val shape = Geo.encodePolyline(pts)
        val v = JSONObject().put("trip", JSONObject().put("legs", org.json.JSONArray().put(JSONObject().put("shape", shape)
            .put("maneuvers", org.json.JSONArray("""[{"time":60,"begin_shape_index":0,"end_shape_index":4},{"time":300,"begin_shape_index":4,"end_shape_index":10},{"time":0,"begin_shape_index":10,"end_shape_index":10}]""")))))
        val r = Router.parseValhalla(v.toString())
        assertEquals(360.0, r.totalSec, 1e-6)
        assertEquals(60.0, r.secAt(r.cumKm[4]), 1e-6)
        val edges = JSONObject().put("shape", shape).put("edges", org.json.JSONArray("""[{"speed_limit":90,"begin_shape_index":0,"end_shape_index":3},{"begin_shape_index":3,"end_shape_index":5},{"speed_limit":110,"begin_shape_index":5,"end_shape_index":10}]"""))
        Router.applyLimits(r, 0, edges.toString())
        assertEquals(90.0, r.limit[2], 0.0)
        assertTrue(r.limit[4].isNaN())
        assertEquals(110.0, r.limit[9], 0.0)
        val o = JSONObject("""{"routes":[{"duration":100,"legs":[{"annotation":{"duration":[10,10,10,10,10,10,10,10,10,10]}}]}]}""")
        o.getJSONArray("routes").getJSONObject(0).put("geometry", shape)
        assertEquals(100.0, Router.parseOsrm(o.toString()).totalSec, 1e-6)
    }

    @Test fun parsesPlacesAlongTheRoad() {
        val r = straight(100.0)
        val p = r.pointAt(40.0)
        val body = """{"elements":[
          {"type":"node","id":1,"lat":${p.lat},"lon":${p.lon},"tags":{"amenity":"fuel","brand":"Esso","opening_hours":"24/7"}},
          {"type":"node","id":1,"lat":${p.lat},"lon":${p.lon},"tags":{"amenity":"fuel","brand":"Esso"}},
          {"type":"way","id":2,"center":{"lat":${p.lat},"lon":${p.lon}},"tags":{"amenity":"fuel","name":"Co-op Cardlock"}},
          {"type":"way","id":3,"center":{"lat":${p.lat},"lon":${p.lon}},"tags":{"highway":"rest_area"}},
          {"type":"node","id":4,"lat":${p.lat},"lon":${p.lon},"tags":{"place":"town","name":"Virden"}}]}"""
        val f = Along.parse(listOf(body), r)
        assertEquals(listOf("Esso", "Rest area"), f.pois.map { it.name })
        assertTrue(f.pois[0].open24)
        assertEquals("Virden", Planner.townNear(f.towns, 45.0))
    }

    @Test fun spotsAnUnfinishedStationList() {
        assertTrue(Along.complete("""{"elements":[]}"""))
        assertFalse(Along.complete("""{"elements":[],"remark":"runtime error: Query timed out"}"""))
        assertFalse(Along.complete("<html>busy</html>"))
    }

    @Test fun photonAnswersReadLikeOverpassOnes() {
        val r = straight(100.0)
        val p = r.pointAt(40.0)
        val els = org.json.JSONArray()
        with(Along) {
            els.addPhoton("""{"features":[
              {"geometry":{"coordinates":[${p.lon},${p.lat}]},"properties":{"osm_type":"N","osm_id":7,"osm_key":"amenity","osm_value":"fuel","name":"Esso"}},
              {"geometry":{"coordinates":[${p.lon + 1},${p.lat}]},"properties":{"osm_type":"N","osm_id":8,"osm_key":"amenity","osm_value":"fuel","name":"Far"}},
              {"geometry":{"coordinates":[${p.lon},${p.lat}]},"properties":{"osm_type":"N","osm_id":9,"osm_key":"place","osm_value":"town","name":"Virden"}}]}""")
        }
        val f = Along.parse(listOf(JSONObject().put("elements", els).toString()), r)
        assertEquals(listOf("Esso"), f.pois.map { it.name })
        assertEquals("Virden", f.towns.single().name)
    }

    @Test fun parsesSearch() {
        val b = """{"features":[{"geometry":{"coordinates":[-104.6,50.45]},"properties":{"name":"Regina","state":"Saskatchewan","country":"Canada"}}]}"""
        val p = Search.parse(b).single()
        assertEquals("Saskatchewan, Canada", p.detail)
        assertEquals(50.45, p.lat, 0.0)
    }

    @Test fun readsGoogleMapsShares() {
        val r = MapsShare.read("Banff National Park\nhttps://maps.app.goo.gl/abc") {
            "https://www.google.com/maps/place/Banff+National+Park/@51.4,-116.5,10z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d51.4968464!4d-115.9280562"
        }!!
        assertEquals(51.4968464, r.place!!.lat, 0.0)
        assertEquals("Banff National Park", r.place!!.name)
        val d = MapsShare.fromUrl("https://www.google.com/maps/dir/Winnipeg,+MB/Regina,+SK/@50,-100,7z/data=!3m1", null)!!
        assertEquals("Regina, SK", d.query!!.replace("+", " "))
        assertNotNull(MapsShare.fromUrl("https://maps.google.com/?q=49.89,-97.13", null)!!.place)
        // Link can't be opened: fall back to the name.
        assertEquals("Moose Jaw", MapsShare.read("Moose Jaw\nhttps://maps.app.goo.gl/x") { throw java.io.IOException() }!!.query)
    }

    @Test fun mapsLinkCarriesTheStops() {
        val u = MainActivity.mapsUrl(com.jason.roadtrip.net.Place("R", "", 50.0, -104.0), listOf(LatLon(49.0, -99.0), LatLon(49.5, -101.0)))
        assertTrue(u, u.endsWith("destination=50.0,-104.0&waypoints=49.0%2C-99.0%7C49.5%2C-101.0"))
    }

    @Test fun tripSurvivesSaving() {
        val t = Fake.trip(now)
        t.route.limit.fill(Double.NaN, 100, 120)
        val u = TripJson.read(JSONObject(TripJson.write(t).toString()))
        assertEquals(t.route.totalSec, u.route.totalSec, 1.0)
        assertEquals(110.0, u.route.limit[90], 0.0)
        assertTrue(u.route.limit[110].isNaN())
        assertEquals(110.0, u.route.limit[130], 0.0)
        assertEquals(t.wx[9].at(now), u.wx[9].at(now))
        assertEquals(t.pois, u.pois)
    }
}

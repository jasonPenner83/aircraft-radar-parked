package com.jason.roadtrip

import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Own
import com.jason.roadtrip.core.RoadReport
import com.jason.roadtrip.core.Move
import com.jason.roadtrip.core.Turn
import com.jason.roadtrip.core.Turns
import com.jason.roadtrip.core.Pace
import com.jason.roadtrip.core.Planner
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Settings
import com.jason.roadtrip.core.Skip
import com.jason.roadtrip.core.Stop
import com.jason.roadtrip.core.WxPoint
import com.jason.roadtrip.net.Along
import com.jason.roadtrip.net.Forecast
import com.jason.roadtrip.net.MapsShare
import com.jason.roadtrip.net.Place
import com.jason.roadtrip.net.Roads
import com.jason.roadtrip.net.Router
import com.jason.roadtrip.net.Search
import org.json.JSONArray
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

    @Test fun drivingTimeFollowsTheLimitOnlyOnHighways() {
        val r = straight(300.0)
        assertEquals(3 * 3600.0, Pace.seconds(r, 0.0, r.totalKm, 0.0), 20.0)
        assertEquals(2.5 * 3600, Pace.seconds(r, 0.0, r.totalKm, 20.0), 20.0)
        assertEquals(3.75 * 3600, Pace.seconds(r, 0.0, r.totalKm, -20.0), 20.0)
        assertEquals(3600.0, Pace.seconds(r, 100.0, 200.0, 0.0), 20.0)
        r.limit.fill(50.0)
        assertEquals(Pace.seconds(r, 0.0, 300.0, 0.0), Pace.seconds(r, 0.0, 300.0, 20.0), 1e-6)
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
        assertNotNull(MapsShare.fromUrl("https://maps.google.com/?q=49.89,-97.13", null)!!.place)
        // Link can't be opened: fall back to the name.
        assertEquals("Moose Jaw", MapsShare.read("Moose Jaw\nhttps://maps.app.goo.gl/x") { throw java.io.IOException() }!!.query)
    }

    private val shared = "https://www.google.com/maps/dir/Winnipeg,+MB/Tim+Hortons,+Brandon,+MB+R7A+1A1/Regina,+SK/@49.9,-101,7z/am=t/" +
        "data=!3m1!4b1!4m24!4m23!1m10!1m1!1s0x52ea73fbf91a2b11:0x2b2a1afac6b9ca64!2m2!1d-97.1384!2d49.8954" +
        "!3m4!1m2!1d-98.2920!2d49.9728!3s0x52c1:0x1!1m5!1m1!1s0x52e7:0x2!2m2!1d-99.9501!2d49.8485" +
        "!1m5!1m1!1s0x531c:0x3!2m2!1d-104.6189!2d50.4452!3e0?g_st=ac"

    @Test fun readsSharedDirections() {
        // Android shares the written steps first, then the link.
        val r = MapsShare.read("From Winnipeg\nTo Regina\n1. Head west\n2. Keep left\n3. Arrive\nhttps://maps.app.goo.gl/x") { shared }!!.route!!
        assertEquals(4, r.size)
        assertEquals(LatLon(49.8954, -97.1384), r[0].at)
        assertEquals(LatLon(49.9728, -98.2920), r[1].at)
        assertEquals(listOf(true, false, true, true), r.map { it.stop })
        assertEquals("Tim Hortons", MapsShare.shortName(r[2].name))
        assertEquals(LatLon(50.4452, -104.6189), r[3].at)
    }

    @Test fun directionsWithoutCoordinatesAreLookedUp() {
        val r = MapsShare.fromUrl("https://www.google.com/maps/dir//Tim+Hortons,+12+Main+St,+Brandon,+MB+R7A+1A1/50.44,-104.61/@50,-100,7z", null)!!.route!!
        val asked = ArrayList<String>()
        val l = MapsShare.locate(r, LatLon(49.9, -97.1)) { q, _ ->
            asked += q
            if (q.startsWith("12 Main")) listOf(com.jason.roadtrip.net.Place("x", "", 49.8, -99.9)) else emptyList()
        }
        assertEquals(listOf("Tim Hortons, 12 Main St, Brandon, MB", "12 Main St, Brandon, MB"), asked)
        assertNull(l[0].at)
        assertEquals(LatLon(49.8, -99.9), l[1].at)
        assertEquals(LatLon(50.44, -104.61), l[2].at)
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { MapsShare.locate(r, null) { _, _ -> emptyList() } }
    }

    @Test fun aStartInAnotherCityIsNotTaken() {
        val r = listOf(MapsShare.Point("12 Example St, Brandon, MB R7A 1A1", null, true), MapsShare.Point("Regina, SK", null, true))
        val wrong = Place("Example Street", "Ottawa, Ontario, Canada", 45.4, -75.7)
        val right = Place("12 Example Street", "Brandon, Manitoba, Canada", 49.84, -99.95)
        val regina = Place("Regina", "Saskatchewan, Canada", 50.45, -104.6)
        val near = LatLon(49.9, -99.9)
        fun run(vararg streets: Place) = MapsShare.locate(r, near) { q, _ -> if (q.contains("Example")) streets.toList() else if (q.contains("Regina")) listOf(regina) else emptyList() }
        assertEquals(49.84, run(wrong, right)[0].at!!.lat, 0.0)
        // Nothing in the right city: use the phone's location, not Ontario.
        assertNull(run(wrong)[0].at)
        assertEquals(50.45, run(wrong)[1].at!!.lat, 0.0)
        // No signal for the lookup isn't a reason to fail either.
        assertNull(MapsShare.locate(r.take(1), near) { _, _ -> throw java.io.IOException("x") }[0].at)
    }

    @Test fun stopsMoveAndRoadsChange() {
        fun stop(n: String) = Via(n, 50.0, -100.0 - n[0].code, true)
        fun point(lat: Double) = Via("", lat, -101.0, false)
        val l = listOf(point(1.0), stop("A"), point(2.0), stop("B"), point(3.0), stop("C"), point(4.0))
        fun show(v: List<Via>) = v.joinToString(" ") { if (it.stop) it.name else "${it.lat.toInt()}" }
        // Only the points around the two stops that swap are dropped.
        assertEquals("B A C 4", show(Edits.move(l, l[1], 1)))
        assertEquals("1 A C B", show(Edits.move(l, l[5], -1)))
        assertEquals(l, Edits.move(l, l[1], -1))
        val p = listOf(LatLon(8.0, 0.0), LatLon(9.0, 0.0))
        assertEquals("8 9 A 2 B 3 C 4", show(Edits.shape(l, 0, p)))
        assertEquals("1 A 2 B 8 9 C 4", show(Edits.shape(l, 2, p)))
        assertEquals("1 A 2 B 3 C", show(Edits.shape(l, 3, emptyList())))
    }

    @Test fun otherWaysAreToldApart() {
        fun way(mid: Double): Route {
            val pts = listOf(LatLon(50.0, -100.0), LatLon(50.0, -101.0), LatLon(mid, -102.0), LatLon(50.0, -103.0), LatLon(50.0, -104.0))
                .zipWithNext().flatMap { (a, b) -> (0 until 50).map { k -> LatLon(a.lat + (b.lat - a.lat) * k / 50, a.lon + (b.lon - a.lon) * k / 50) } } + LatLon(50.0, -104.0)
            return Route.build(pts, listOf(Triple(0, pts.size - 1, 10_000.0)))
        }
        val w = com.jason.roadtrip.core.Ways.sort(listOf(way(50.0), way(50.002), way(50.5)))
        assertEquals(2, w.size)
        assertTrue(w[0].through.isEmpty())
        // One point is enough to bring the router back to it, and it lies where the roads differ.
        assertEquals(1, w[1].through.size)
        assertTrue(w[1].through[0].lat > 50.4)
        // Two ways that share their longest stretch need a spot where they part.
        fun line(vararg p: LatLon) = p.toList().zipWithNext().flatMap { (a, b) -> (0 until 50).map { k -> LatLon(a.lat + (b.lat - a.lat) * k / 50, a.lon + (b.lon - a.lon) * k / 50) } }
            .plus(p.last()).let { Route.build(it, listOf(Triple(0, it.size - 1, 10_000.0))) }
        val end = LatLon(50.0, -106.0)
        val shared = arrayOf(LatLon(50.0, -100.0), LatLon(49.0, -100.0), LatLon(49.0, -104.0))
        val three = com.jason.roadtrip.core.Ways.sort(listOf(line(shared[0], end), line(*shared, end), line(*shared, LatLon(50.0, -104.0), end)))
        assertEquals(3, three.size)
        for (x in three.drop(1)) for (y in three - x) assertTrue(x.through.any { y.route.snap(it).offKm > 1 })
        assertTrue(com.jason.roadtrip.core.Ways.same(way(50.001), way(50.0)))
        assertFalse(com.jason.roadtrip.core.Ways.same(way(50.5), way(50.0)))
        val r = way(50.0).apply { turns = listOf(Turn(0.0, Move.RIGHT, "", "PTH 1 West", ""), Turn(100.0, Move.RIGHT, "", "16", ""), Turn(260.0, Move.RIGHT, "", "Highway 1", ""), Turn(totalKm, Move.ARRIVE, "", "", "")) }
        assertEquals("Hwy 16, Hwy 1", com.jason.roadtrip.core.Ways.roads(r))
        assertEquals(50.9, Router.parseRoad("""[{"edges":[{"correlated_lat":50.9,"correlated_lon":-101.1}]}]""")!!.lat, 0.0)
        assertNull(Router.parseRoad("""[{"edges":null}]"""))
    }

    @Test fun readsOtherDirectionLinks() {
        val a = MapsShare.fromUrl("https://www.google.com/maps/dir/?api=1&destination=50.4,-104.6&waypoints=49.8,-99.9%7C49.9,-101.2", null)!!.route!!
        assertEquals(listOf(null, 49.8, 49.9, 50.4), a.map { it.at?.lat })
        val b = MapsShare.fromUrl("https://maps.google.com/maps?saddr=Winnipeg&daddr=Brandon,+MB+to:Regina,+SK&dirflg=d", null)!!.route!!
        assertEquals(listOf("Winnipeg", "Brandon, MB", "Regina, SK"), b.map { it.name })
        // Nonsense in the undocumented part must not crash or invent places.
        val c = MapsShare.fromUrl("https://www.google.com/maps/dir/A/B/data=!4m99!1m5!x!2m2!1dfoo", null)!!.route!!
        assertEquals(listOf(null, null), c.map { it.at })
    }

    @Test fun outAndBackFindsEachPassInOrder() {
        val out = (0..300).map { LatLon(50.0 + it * .003, -100.0) }
        val r = Route.build(out + out.reversed().drop(1), emptyList())
        val mid = LatLon(50.3, -100.0)
        val first = r.firstPass(mid, 0.0)
        assertEquals(33.4, first, .3)
        assertEquals(r.totalKm - 33.4, r.firstPass(mid, first + 40), .3)
    }

    @Test fun leavingTheRouteKeepsWhatIsStillAhead() {
        val v = listOf(Via("Passed", 50.1, -100.0, true, 10.0), Via("", 50.3, -100.0, false, 34.0), Via("Lunch", 50.35, -100.0, true, 39.0), Via("", 51.0, -100.0, false, 111.0))
        assertEquals(listOf("Lunch", ""), TripEngine.viasAhead(v, 25.0, LatLon(50.22, -100.0)).map { it.name })
        assertEquals("By way of Passed, Lunch and 2 route points.", MainActivity.viaText(v))
        assertNull(MainActivity.viaText(emptyList()))
    }

    @Test fun aNightIsPlannedBackFromTheDeadline() {
        val r = straight(1300.0)
        val pois = (1..25).map { Fake.poi(r, it * 50.0, "S$it") }
        val off = -6 * 3600
        val start = java.time.LocalDateTime.of(2026, 12, 28, 9, 0).toEpochSecond(java.time.ZoneOffset.ofTotalSeconds(off))
        val by = start + 30 * 3600 // 3 PM the next day
        val p = Planner.plan(r, pois, emptyList(), 0.0, start, 87.0, 0.0, s, listOf(Own(780.0, "Saskatoon", 52.0, -106.0, off)), by)
        val bed = p.stops.single { it.night }
        assertTrue(p.spare!! in 1700..1900)
        assertEquals(by - 1800, p.arrival, 61)
        val go = java.time.Instant.ofEpochSecond(bed.eta + bed.minutes * 60L).atOffset(java.time.ZoneOffset.ofTotalSeconds(off))
        assertEquals(29, go.dayOfMonth)
        assertTrue("$go", go.hour in 7..10)
        assertNull(p.leaveBy)
        assertTrue(p.warnings.toString(), p.warnings.isEmpty())
        assertTrue(p.stopMinutes < 200)
        // Driving hours restart after the night, so there's no break right outside Saskatoon.
        assertTrue(p.stops.none { it.rest && !it.night && it.km > 780 && it.km < 860 })
        // Without a deadline: 8 AM.
        val q = Planner.plan(r, pois, emptyList(), 0.0, start, 87.0, 0.0, s, listOf(Own(780.0, "Saskatoon", 52.0, -106.0, off)))
        val b = q.stops.single { it.night }
        assertEquals(8 * 3600L, Math.floorMod(b.eta + b.minutes * 60L + off, 86400L), 60)
        // A deadline that leaves no night says so.
        val late = Planner.plan(r, pois, emptyList(), 0.0, start, 87.0, 0.0, s, listOf(Own(780.0, "Saskatoon", 52.0, -106.0, off)), start + 14 * 3600)
        assertTrue(late.warnings.any { it.contains("no time to sleep") })
        assertTrue(late.spare!! < 0)
    }

    private fun skipOf(x: Stop) = Skip(x.km, x.lat, x.lon, x.rest, x.fuel)

    @Test fun skippingABreakPushesThrough() {
        val r = straight(500.0) // five hours, breaks every two
        val pois = (1..9).map { Fake.poi(r, it * 50.0, "S$it") }
        fun plan(k: List<Skip>, from: Double = 0.0, since: Double = 0.0) =
            Planner.plan(r, pois, emptyList(), from, now, 87.0, since, s, skips = k)
        val a = plan(emptyList())
        assertEquals(2, a.stops.size)
        val last = a.stops.last()
        val b = plan(listOf(skipOf(last).copy(fuel = false)))
        assertEquals(listOf(a.stops[0].km), b.stops.map { it.km })
        assertEquals(a.arrival - last.minutes * 60L, b.arrival, 2)
        // Skipping the first times the next one from there instead of offering a stop just past it.
        val first = a.stops[0]
        val c = plan(listOf(skipOf(first).copy(fuel = false)))
        assertTrue(c.stops.toString(), c.stops.none { it.rest && it.km < first.km + 140 })
        // Still holds when the break is already overdue on the way there.
        val d = plan(listOf(skipOf(first).copy(fuel = false)), first.km - 20, 8000.0)
        assertTrue(d.stops.none { it.rest && it.km < first.km + 140 })
    }

    @Test fun skippingFuelMovesItToAnotherStation() {
        val r = straight(900.0)
        val pois = (1..17).map { Fake.poi(r, it * 50.0, "S$it") }
        val a = Planner.plan(r, pois, emptyList(), 0.0, now, 87.0, 0.0, s)
        val f = a.stops.first { it.fuel }
        val b = Planner.plan(r, pois, emptyList(), 0.0, now, 87.0, 0.0, s, skips = listOf(skipOf(f)))
        assertTrue(b.stops.none { it.name == f.name })
        assertTrue(b.stops.any { it.fuel })
        assertTrue(b.stops.all { it.arrivePct >= 19 })
        assertTrue(b.warnings.toString(), b.warnings.isEmpty())
    }

    @Test fun leaveByWorksBackFromTheDeadline() {
        val p = Planner.plan(straight(150.0), emptyList(), emptyList(), 0.0, now, 87.0, 0.0, s, arriveBy = now + 4 * 3600)
        assertEquals(now + 4 * 3600 - 1800 - 5400, p.leaveBy!!, 2)
        assertEquals(9000L, p.spare!!, 2)
    }

    @Test fun ownStopsWinWhenGoogleMapsHasNoRoom() {
        val own = (1..5).map { it * 100.0 to LatLon(it.toDouble(), 0.0) }
        val plan = (1..8).map { it * 90.0 to LatLon(-it.toDouble(), 0.0) }
        val w = MainActivity.waypoints(own, plan)
        assertEquals(9, w.size)
        assertTrue(w.containsAll(own.map { it.second }))
        assertEquals(-1.0, w.first().lat, 0.0)
    }

    @Test fun mapsLinkCarriesTheStops() {
        val u = MainActivity.mapsUrl(com.jason.roadtrip.net.Place("R", "", 50.0, -104.0), listOf(LatLon(49.0, -99.0), LatLon(49.5, -101.0)))
        assertTrue(u, u.endsWith("destination=50.0,-104.0&waypoints=49.0%2C-99.0%7C49.5%2C-101.0"))
    }

    @Test fun tripSurvivesSaving() {
        val t = Fake.trip(now).let { Trip(it.dest, it.departEpoch, it.route, it.pois, it.towns, it.wx, it.wxAt, vias = listOf(Via("Lunch", 49.8, -99.9, true, 205.0, kind = StopKind.NIGHT)), arriveBy = 1234, skips = listOf(Skip(50.0, 1.0, 2.0, true, false))) }
        t.route.limit.fill(Double.NaN, 100, 120)
        val u = TripJson.read(JSONObject(TripJson.write(t).toString()))
        assertEquals(t.route.totalSec, u.route.totalSec, 1.0)
        assertEquals(110.0, u.route.limit[90], 0.0)
        assertTrue(u.route.limit[110].isNaN())
        assertEquals(110.0, u.route.limit[130], 0.0)
        assertEquals(t.wx[9].at(now), u.wx[9].at(now))
        assertEquals(t.pois, u.pois)
        assertEquals(t.vias, u.vias)
        assertEquals(1234L, u.arriveBy)
        assertEquals(t.skips, u.skips)
        assertTrue(TripJson.read(TripJson.write(t).apply { remove("vias") }).vias.isEmpty())
    }

    @Test fun readsTurnsAcrossLegs() {
        val pts = (0..10).map { LatLon(50.0, -100.0 + it * .01) }
        fun m(type: Int, at: Int, to: Int, text: String) = JSONObject().put("type", type).put("begin_shape_index", at).put("end_shape_index", to)
            .put("time", 60).put("instruction", text).put("verbal_pre_transition_instruction", "$text!").put("street_names", JSONArray(listOf("Main St")))
        fun leg(a: Int, b: Int, vararg ms: JSONObject) = JSONObject().put("shape", Geo.encodePolyline(pts.subList(a, b + 1))).put("maneuvers", JSONArray(ms.toList()))
        val r = Router.parseValhalla(JSONObject().put("trip", JSONObject().put("legs", JSONArray(listOf(
            leg(0, 5, m(1, 0, 2, "Drive east."), m(10, 2, 5, "Turn right onto Main St."), m(4, 5, 5, "You have arrived.")),
            leg(5, 10, m(1, 0, 3, "Drive east."), m(8, 3, 4, "Continue."), m(15, 4, 5, "Turn left."), m(4, 5, 5, "You have arrived.")),
        )))).toString())
        assertEquals(listOf("Turn right onto Main St", "Turn left", "Arrive at your destination"), r.turns.map { it.text })
        assertEquals(r.cumKm[2], r.turns[0].km, 1e-6)
        assertEquals(r.cumKm[10], r.turns[1].km, 1e-6)
        assertEquals(r.totalKm, r.turns[2].km, 1e-6)
        assertEquals("Main St", r.turns[0].road)
    }

    @Test fun readsTheOtherRoutersTurns() {
        fun s(type: String, way: String, d: Double, name: String, extra: JSONObject.() -> Unit = {}) = JSONObject()
            .put("distance", d).put("name", name).put("maneuver", JSONObject().put("type", type).put("modifier", way)).apply(extra)
        assertEquals(null, Turns.osrm(s("depart", "", 1.0, "A"), 0.0))
        assertEquals("Turn right onto Main St", Turns.osrm(s("turn", "right", 1.0, "Main St"), 0.0)!!.text)
        assertEquals("Turn slightly left onto A", Turns.osrm(s("turn", "slight left", 1.0, "A"), 0.0)!!.text)
        assertEquals("Keep left onto A", Turns.osrm(s("fork", "slight left", 1.0, "A"), 0.0)!!.text)
        assertEquals("Take exit 12 on the right toward Brandon", Turns.osrm(s("off ramp", "slight right", 1.0, "") { put("exits", "12").put("destinations", "Brandon") }, 0.0)!!.text)
    }

    @Test fun turnWording() {
        assertEquals("Turn left onto PTH 16/Yellowhead Highway", Turns.tidy("Turn left onto PTH 16/Yellowhead Highway/Route Yellowhead. Continue on PTH 16"))
        assertEquals("Take the ramp toward Dauphin/Russell", Turns.tidy("Take the ramp toward Dauphin/Russell"))
        assertEquals("Turn right onto A/B toward Town", Turns.tidy("Turn right onto A/B/C toward Town"))
        assertEquals("Turn left onto Highway 16, Yellowhead Highway", Turns.aloud("Turn left onto PTH 16, Yellowhead Highway"))
        assertEquals("Turn right onto Highway 10A", Turns.aloud("Turn right onto 10A"))
        assertEquals("Turn right onto 8th Street", Turns.aloud("Turn right onto 8th Street"))
        assertEquals("Turn right onto 97 Street", Turns.aloud("Turn right onto 97 Street"))
        assertEquals("2.4 km", Turns.distance(2.4))
        assertEquals("350 m", Turns.distance(.36))
        assertEquals("40 m", Turns.distance(.042))
        assertEquals("1 kilometre", Turns.spoken(1.02))
        assertEquals("1.5 kilometres", Turns.spoken(1.4))
        assertEquals("50 metres", Turns.spoken(.01))
        assertEquals(1, Turns.stage(2.0, 72.0, 100.0))
        assertEquals(0, Turns.stage(2.0, 144.0, 50.0))
        assertEquals(2, Turns.stage(.4, 30.0, 50.0))
        assertEquals(3, Turns.stage(.09, 6.5, 50.0))
        assertEquals("40 sec", TripEngine.away(41.0))
        assertEquals("3 min", TripEngine.away(182.0))
    }

    @Test fun aMealCountsAndRestartsTheBreakClock() {
        val r = Fake.route()
        val s = Settings(tankL = 87.0)
        fun plan(own: List<Own>) = Planner.plan(r, emptyList(), emptyList(), 0.0, 1_800_000_000L, 87.0, 0.0, s.copy(per100 = 1.0), own)
        val p = plan(listOf(Own(190.0, "Grill", 49.9, -99.0, 0, StopKind.RESTAURANT, 60)))
        val meal = p.stops.first()
        assertEquals("Restaurant", meal.kind)
        assertEquals(1_800_000_000L + r.secAt(190.0).toLong(), meal.eta)
        // The next break is two hours after the meal, not two hours after leaving.
        assertTrue(p.stops.drop(1).all { r.secAt(it.km) - r.secAt(190.0) > 1.4 * 3600 })
        assertEquals(p.startEpoch + r.totalSec.toLong() + p.stopMinutes * 60, p.arrival, 5)
        // A night after a meal still gets its morning worked back from the deadline.
        val by = 1_800_000_000L + 30 * 3600
        val q = Planner.plan(r, emptyList(), emptyList(), 0.0, 1_800_000_000L, 87.0, 0.0, s, listOf(
            Own(290.0, "Virden", 50.0, -101.0, -21600), Own(400.0, "Diner", 50.0, -102.0, -21600, StopKind.FAST_FOOD, 20)), by)
        assertTrue(q.stops.map { it.own }.containsAll(listOf(StopKind.NIGHT, StopKind.FAST_FOOD)))
        assertTrue(q.arrival <= by - 1700)
    }

    private fun assertEquals(a: Long, b: Long, slack: Int) = assertTrue("$a vs $b", Math.abs(a - b) <= slack)

    @Test fun nearbyPlacesAreSortedByDetour() {
        val r = Fake.route()
        val a = r.pointAt(207.0)
        val l = com.jason.roadtrip.net.Search.nearOf(listOf(
            com.jason.roadtrip.net.Place("Far", "", a.lat + .03, a.lon), com.jason.roadtrip.net.Place("Close", "", a.lat + .001, a.lon),
            com.jason.roadtrip.net.Place("Too far", "", a.lat + .09, a.lon)), r, 207.0)
        assertEquals(listOf("Close", "Far"), l.map { it.place.name })
    }

    @Test fun directionsAndStopKindsSurviveSaving() {
        val f = Fake.trip(1_800_000_000L)
        val t = f.copy(vias = listOf(Via("Lunch", 49.9, -99.0, true, 100.0, StopKind.RESTAURANT)))
        val u = TripJson.read(JSONObject(TripJson.write(t).toString()))
        assertEquals(t.vias, u.vias)
        assertEquals(t.route.turns, u.route.turns)
        // Written by an older build: a yes/no for overnight, and no directions.
        val o = TripJson.write(t).apply { remove("turns"); getJSONArray("vias").getJSONArray(0).put(5, true) }
        val v = TripJson.read(JSONObject(o.toString()))
        assertEquals(StopKind.NIGHT, v.vias.single().kind)
        assertTrue(v.route.turns.isEmpty())
    }

    private fun feature(type: String, c: JSONArray, vararg p: Pair<String, Any?>) = JSONObject().put("geometry", JSONObject().put("type", type).put("coordinates", c))
        .put("properties", JSONObject().apply { p.forEach { put(it.first, it.second ?: JSONObject.NULL) } })

    @Test fun roadReportsAreMatchedToTheRoute() {
        val r = Fake.route()
        fun line(a: Double, b: Double) = JSONArray((0..20).map { r.pointAt(a + (b - a) * it / 20).let { p -> JSONArray().put(p.lon).put(p.lat) } })
        val x = r.pointAt(150.0)
        val crossing = JSONArray((-10..10).map { JSONArray().put(x.lon).put(x.lat + it * .01) })
        val cond = JSONObject().put("features", JSONArray(listOf(
            feature("LineString", line(0.0, 100.0), "Primary_Condition" to "Bare", "Secondary_Conditions" to null, "RoadwayName" to "PTH 1", "LastUpdated" to "1800000000"),
            feature("LineString", line(140.0, 100.0), "Primary_Condition" to "Partly Covered", "Secondary_Conditions" to "Ice", "RoadwayName" to "PTH 1", "LastUpdated" to "1800000000"),
            feature("LineString", line(141.0, 180.0), "Primary_Condition" to "Partly Covered", "Secondary_Conditions" to "Loose Snow, Ice", "RoadwayName" to "PTH 1", "LastUpdated" to "1799990000"),
            feature("LineString", crossing, "Primary_Condition" to "Closed"),
            feature("LineString", line(200.0, 230.0), "Primary_Condition" to "Travel Not Recommended"),
            feature("LineString", line(230.0, 250.0), "Primary_Condition" to "Report Not Available"),
        )))
        val at = r.pointAt(300.0)
        val pt = JSONArray().put(at.lon).put(at.lat)
        val ev = JSONObject().put("features", JSONArray(listOf(
            feature("Point", pt, "EventType" to "closures", "Description" to "Road closed due to blowing snow", "RoadwayName" to "Hwy 1", "StartDate" to "1799999000"),
            feature("Point", pt, "EventType" to "closures", "Description" to "Next month", "StartDate" to "1802592000"),
            feature("Point", pt, "EventType" to "roadwork", "Description" to "Shoulder work"),
        )))
        val l = Roads.merge(Roads.parse(listOf(cond.toString(), ev.toString()), r, 1_800_000_000L))
        assertEquals(listOf("Bare", "Partly Covered", "Travel Not Recommended", "Closure"), l.map { it.title })
        assertEquals(listOf("Ice", "Loose Snow"), l[1].more)
        assertEquals(100.0, l[1].from, .5)
        assertEquals(180.0, l[1].to, .5)
        assertEquals(listOf(Risk.OK, Risk.CAUTION, Risk.SEVERE, Risk.SEVERE), l.map { it.risk })
        assertEquals(listOf(false, false, false, true), l.map { it.closed })
        val p = RoadReport(1_800_000_000L, l, listOf("Alberta"))
        assertTrue(p.summary(0.0, r.totalKm).contains("bare 100 km, partly covered 80 km"))
        assertEquals(1_800_000_000L, Roads.time("1800000000000"))
        // Reports from last winter are not used, whatever they say.
        val old = JSONObject().put("features", JSONArray(listOf(feature("LineString", line(0.0, 100.0), "Primary_Condition" to "Bare", "LastUpdated" to "2025-12-16")))).toString()
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { Roads.fresh(listOf(old), 1_800_000_000L) }
        assertEquals("Partly covered snow", Roads.plain("Ptly Cvd Snw"))
        val own = JSONArray(listOf(JSONObject().put("Primary Condition", "Closed").put("Secondary Conditions", JSONArray(listOf("Ice"))).put("LastUpdated", 1_800_000_000L)
            .put("EncodedPolyline", Geo.encodePolyline((0..20).map { r.pointAt(300 + it * 2.0) }, 1e5)))).toString()
        val shut = Roads.parse(Roads.fresh(listOf(Roads.reshape(own)), 1_800_000_000L), r, 1_800_000_000L).single()
        assertTrue(shut.closed && shut.more == listOf("Ice"))
        // Kept with the trip, and carried to a new route.
        val t = Fake.trip(1_800_000_000L).copy(report = p)
        val u = TripJson.read(JSONObject(TripJson.write(t).toString()))
        assertEquals(l, u.report!!.roads)
        assertEquals(4, p.on(r, Fake.route()).roads.size)
        assertEquals(listOf("Manitoba", "Saskatchewan"), Roads.along(r).map { it.name })
    }

    @Test fun placesAreRankedByTheTimeTheyAdd() {
        fun t(vararg s: Any?) = JSONArray(s.map { JSONObject().put("time", it ?: JSONObject.NULL) })
        val into = JSONObject().put("sources_to_targets", JSONArray(listOf(t(300, 200, null, 600)))).toString()
        val out = JSONObject().put("sources_to_targets", JSONArray(listOf(t(420), t(400), t(400)))).toString()
        assertEquals(listOf(2.0, 0.0, null), Router.parseDetours(into, out, 3))
        fun near(min: Double, pump: String?) = com.jason.roadtrip.net.Search.Near(com.jason.roadtrip.net.Place("x", "", 50.0, -100.0), 1.0, .1, pump, min)
        assertTrue("gas next door is worth three minutes", near(3.0, "Shell").cost < near(.5, null).cost)
        assertEquals("Adds about 3 min, Shell next door", near(3.0, "Shell").offText())
    }

    @Test fun fuelIsTakenNextDoorWhenItSavesAStop() {
        val r = Fake.route()
        val s = Settings(tankL = 87.0)
        val pois = listOf(Fake.poi(r, 400.0, "Shell"), Fake.poi(r, 480.0, "Co-op"))
        fun plan(pump: String?, kind: StopKind = StopKind.RESTAURANT) = Planner.plan(r, pois, emptyList(), 0.0, 1_800_000_000L, 87.0, 0.0, s,
            listOf(Own(400.0, "Grill", 49.9, -102.0, 0, kind, s.minutes(kind), pump)))
        val both = plan("Shell")
        val apart = plan(null)
        assertEquals("Restaurant + fuel", both.stops.single { it.own != null }.kind)
        assertEquals(70, both.stops.single { it.own != null }.minutes)
        assertEquals(1, both.stops.count { it.fuel })
        assertTrue(both.stops.size < apart.stops.size && both.arrival <= apart.arrival)
        val gas = plan(null, StopKind.FUEL)
        assertEquals("Gas", gas.stops.single { it.fuel }.kind)
        // Nearly full: no reason to fill up again.
        val full = Planner.plan(r, pois, emptyList(), 0.0, 1_800_000_000L, 87.0, 0.0, s, listOf(Own(60.0, "Grill", 49.9, -98.0, 0, StopKind.RESTAURANT, 60, "Shell")))
        assertFalse(full.stops.first { it.own != null }.fuel)
    }

    @Test fun findsPlacesByTheirName() {
        fun p(n: String) = com.jason.roadtrip.net.Place(n, "", 50.0, -100.0)
        val l = listOf(p("A&W"), p("A & W Restaurant"), p("A and W"), p("West Avenue"), p("McDonald's"), p("Café Ñandú"))
        fun f(q: String) = com.jason.roadtrip.net.Search.called(l, q).map { it.name }
        assertEquals(listOf("A&W", "A & W Restaurant", "A and W"), f("a&w"))
        assertEquals(f("a&w"), f("A and W"))
        assertEquals(listOf("McDonald's"), f("mcdonalds"))
        assertEquals(listOf("Café Ñandú"), f("cafe nandu"))
        assertEquals(emptyList<String>(), f(" & "))
        val o = com.jason.roadtrip.net.Along.places("""{"elements":[{"type":"way","center":{"lat":50.1,"lon":-104.6},"tags":{"name":"A&W","amenity":"fast_food","addr:housenumber":"12","addr:street":"Example Avenue"}},{"type":"node","lat":50.2,"lon":-104.5,"tags":{"name":"A&W"}}]}""")
        assertEquals(2, o.size)
        assertEquals("12 Example Avenue", o[0].detail)
        assertEquals(StopKind.FAST_FOOD, com.jason.roadtrip.net.Search.kindOf(o[0]))
    }
}

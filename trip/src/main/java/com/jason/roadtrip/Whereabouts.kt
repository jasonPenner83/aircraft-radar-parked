package com.jason.roadtrip

import android.content.Context
import android.location.Location
import android.location.altitude.AltitudeConverter
import android.os.Build
import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.LatLon
import com.jason.roadtrip.core.Zones
import com.jason.roadtrip.net.Region
import com.jason.roadtrip.net.Router
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the info page shows: position, height, and which province or state and time zone that's in. */
object Whereabouts {
    /** Metres above sea level, or not a number while that isn't known. */
    var altitude = Double.NaN; private set
    var accuracy = Double.NaN; private set
    var region: Region? = null; private set

    /** The name of the road when it was last looked up, where that was, and how far along the trip. */
    private class Road(val name: String?, val at: LatLon, val km: Double)
    private var road: Road? = null
    private var askingRoad = false
    private var roadAt = 0L
    private val roads = Executors.newSingleThreadExecutor { r -> Thread(r, "road").apply { isDaemon = true } }

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "whereabouts").apply { isDaemon = true } }
    private var asking = false
    private var triedAt = 0L

    /** GPS measures height from a smooth model of the earth, which is tens of metres off sea level. */
    private var toSea = Double.NaN
    private var toSeaAt: LatLon? = null
    private var converting = false

    fun fix(c: Context, l: Location) {
        accuracy = if (l.hasAccuracy()) l.accuracy.toDouble() else Double.NaN
        if (!l.hasAltitude() || Build.VERSION.SDK_INT < 34) return
        if (l.hasMslAltitude()) {
            altitude = l.mslAltitudeMeters
            return
        }
        val p = LatLon(l.latitude, l.longitude)
        if (!toSea.isNaN()) altitude = l.altitude + toSea
        if (converting || toSeaAt?.let { Geo.km(it, p) < 10 } == true) return
        converting = true
        val copy = Location(l)
        io.execute {
            // Reads a map of sea level from the phone's storage.
            val off = runCatching {
                AltitudeConverter().addMslAltitudeToLocation(c, copy)
                copy.mslAltitudeMeters - copy.altitude
            }.getOrDefault(Double.NaN)
            TripEngine.main.post {
                converting = false
                toSeaAt = p
                if (!off.isNaN()) toSea = off
            }
        }
    }

    /** Looks the place up again after a few kilometres, and the road sooner. Called while the page is showing. */
    fun look(e: TripEngine) {
        val p = e.here ?: return
        lookRoad(e, p)
        val last = region
        if (asking || System.currentTimeMillis() - triedAt < 20_000 || (last != null && Geo.km(last.at, p) < 3)) return
        asking = true
        triedAt = System.currentTimeMillis()
        io.execute {
            val r = Region.at(p, last)
            TripEngine.main.post {
                asking = false
                if (r != null) region = r
                e.refresh()
            }
        }
    }

    private fun lookRoad(e: TripEngine, p: LatLon) {
        if (askingRoad || System.currentTimeMillis() - roadAt < 15_000 || road?.let { it.name != null && Geo.km(it.at, p) < .3 } == true) return
        askingRoad = true
        roadAt = System.currentTimeMillis()
        val km = e.kmNow
        val way = if (!e.speed.isNaN() && e.speed > 15) e.heading else Double.NaN
        roads.execute {
            val r = runCatching { Road(Router.roadName(p, way), p, km) }.getOrNull()
            TripEngine.main.post {
                askingRoad = false
                if (r != null) road = r
                e.refresh()
            }
        }
    }

    /** A turn made since the last answer knows better, and so does the route when there's no signal. */
    private fun roadNow(e: TripEngine): String {
        val p = e.here ?: return "Waiting for GPS"
        val r = road?.takeIf { Geo.km(it.at, p) < 2 }
        val turned = e.trip?.takeIf { e.driving }?.route?.turns?.lastOrNull { it.km <= e.kmNow && it.road.isNotEmpty() }
        if (turned != null && (r?.name == null || turned.km > r.km)) return turned.road
        return when {
            r != null -> r.name ?: "No name on the map"
            askingRoad -> "Looking it up"
            else -> "Needs a signal to look up"
        }
    }

    class Line(val name: String, val value: String)

    fun lines(e: TripEngine): List<Line> {
        val p = e.here
        val r = region
        // On the prairies the borders are known without a signal.
        val known = p?.let { Zones.at(it) } ?: r?.zone?.id
        val off = (known ?: ZoneId.systemDefault().id).let { Zones.offset(it, e.now()) } ?: 0
        val prov = p?.let { Zones.at(it) }?.let { Zones.name(it).removeSuffix(" time") }
        val far = if (r != null && p != null) Geo.km(r.at, p) else 0.0
        val height = if (!altitude.isNaN()) altitude else r?.ground ?: Double.NaN
        return listOfNotNull(
            Line("Position", if (p == null) "Waiting for GPS" else "${degrees(p.lat, "N", "S")}, ${degrees(p.lon, "E", "W")}" +
                (if (accuracy.isNaN()) "" else "  ±${accuracy.roundToInt()} m")),
            Line("Road", roadNow(e)),
            Line("Speed", if (e.speed.isNaN()) "No reading" else "${e.speed.roundToInt()} km/h" + (e.trip?.route?.limitAt(e.kmNow)?.takeIf { !it.isNaN() }?.let { ", limit ${it.roundToInt()}" } ?: "")),
            Line("Track", if (e.heading.isNaN()) "Shows once you're moving" else track(e.heading)),
            Line(if (altitude.isNaN() && !height.isNaN()) "Ground height" else "Altitude",
                if (height.isNaN()) "No reading" else String.format(Locale.CANADA, "%,d m (%,d ft)", height.roundToInt(), (height / .3048).roundToInt())),
            Line(if (prov == null && r?.country == "United States") "State" else "Province", when {
                prov != null -> prov
                r == null -> if (asking) "Looking it up" else "Needs a signal to look up"
                r.name.isEmpty() -> r.country.ifEmpty { "Unknown" }
                far > 10 -> "${r.name}, as of ${far.roundToInt()} km ago"
                r.country.isEmpty() || r.country == "Canada" -> r.name
                else -> "${r.name}, ${r.country}"
            }),
            Line("Time zone", (known?.let { Zones.name(it) } ?: "From the phone") + ", " + Zones.utc(off)),
            Line("Local time", e.time(e.now(), off)),
            e.clocks()?.let { Line("Home time", it.home) },
        )
    }

    private fun degrees(d: Double, plus: String, minus: String) = String.format(Locale.US, "%.5f° %s", abs(d), if (d < 0) minus else plus)

    private fun track(d: Double): String {
        val n = Math.floorMod(d.roundToInt(), 360)
        val names = listOf("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest")
        return String.format(Locale.US, "%03d° %s", if (n == 0) 360 else n, names[Math.floorMod(((d + 22.5) / 45).toInt(), 8)])
    }

    internal fun setForTest(r: Region?, height: Double, acc: Double, on: String? = null, km: Double = 0.0) {
        road = on?.let { Road(it, TripEngine.here!!, km) }
        roadAt = Long.MAX_VALUE / 2
        region = r
        altitude = height
        accuracy = acc
        triedAt = Long.MAX_VALUE / 2
    }
}

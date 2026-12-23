package com.jason.roadtrip

import com.jason.roadtrip.core.Geo
import com.jason.roadtrip.core.Poi
import com.jason.roadtrip.core.Risk
import com.jason.roadtrip.core.Road
import com.jason.roadtrip.core.RoadReport
import com.jason.roadtrip.core.Route
import com.jason.roadtrip.core.Move
import com.jason.roadtrip.core.Skip
import com.jason.roadtrip.core.StopKind
import com.jason.roadtrip.core.Turn
import com.jason.roadtrip.core.Town
import com.jason.roadtrip.core.Wx
import com.jason.roadtrip.core.WxPoint
import org.json.JSONArray
import org.json.JSONObject

/** Saves a planned trip, so it survives a dead zone or the app being closed. */
object TripJson {
    fun write(t: Trip): JSONObject {
        val r = t.route
        // Limits as runs: [first index, limit] each time the value changes.
        val lim = JSONArray()
        var prev = Double.NaN
        for (i in r.limit.indices) {
            val v = r.limit[i]
            if (i == 0 || (v != prev && !(v.isNaN() && prev.isNaN()))) lim.put(i).put(if (v.isNaN()) 0 else v)
            prev = v
        }
        return JSONObject()
            .put("dest", placeJson(t.dest)).put("depart", t.departEpoch)
            .put("shape", Geo.encodePolyline(r.pts))
            .put("sec", JSONArray(r.cumSec.map { Math.round(it * 10) / 10.0 }))
            .put("limits", lim).put("wxAt", t.wxAt).put("gaps", JSONArray(t.gaps))
            .put("vias", JSONArray(t.vias.map { JSONArray().put(it.name).put(it.lat).put(it.lon).put(it.stop).put(it.km).put(it.kind.name) }))
            .put("turns", JSONArray(r.turns.map { JSONArray().put(it.km).put(it.move.name).put(it.text).put(it.road).put(it.say) }))
            .put("by", t.arriveBy)
            .put("roads", t.report?.let { p ->
                JSONObject().put("at", p.at).put("missing", JSONArray(p.missing)).put("l", JSONArray(p.roads.map {
                    JSONArray().put(it.from).put(it.to).put(it.risk.name).put(it.title).put(JSONArray(it.more)).put(it.road).put(it.updated).put(it.event)
                }))
            })
            .put("skips", JSONArray(t.skips.map { JSONArray().put(it.km).put(it.lat).put(it.lon).put(it.rest).put(it.fuel) }))
            .put("pois", JSONArray(t.pois.map {
                JSONArray().put(it.km).put(it.offKm).put(it.lat).put(it.lon).put(it.name).put(it.fuel).put(it.open24)
            }))
            .put("towns", JSONArray(t.towns.map { JSONArray().put(it.km).put(it.offKm).put(it.name).put(it.rank) }))
            .put("wx", JSONArray(t.wx.map { w ->
                JSONObject().put("km", w.km).put("name", w.name).put("off", w.utcOffsetSec)
                    .put("t", JSONArray(w.times.toList()))
                    .put("h", JSONArray(w.hours.map { h ->
                        if (h == null) JSONObject.NULL else JSONArray().put(h.code).put(h.tempC).put(h.feelsC).put(h.snowCm)
                            .put(h.rainMm).put(h.snowDepthM).put(h.visM).put(h.windKmh).put(h.gustKmh).put(h.day)
                    }))
            }))
    }

    private fun <T> JSONArray.list(f: (Int) -> T) = (0 until length()).map(f)

    /** Older files say true or false for "overnight" here. */
    private fun kind(s: String) = if (s == "true") StopKind.NIGHT else StopKind.entries.firstOrNull { it.name == s } ?: StopKind.PASS

    fun read(o: JSONObject): Trip {
        val pts = Geo.decodePolyline(o.getString("shape"))
        val s = o.getJSONArray("sec")
        val base = Route.build(pts, emptyList())
        val r = Route(pts, base.cumKm, DoubleArray(pts.size) { s.getDouble(it) })
        r.turns = o.optJSONArray("turns")?.let { a ->
            a.list { i -> a.getJSONArray(i).let { Turn(it.getDouble(0), Move.valueOf(it.getString(1)), it.getString(2), it.getString(3), it.getString(4)) } }
        } ?: emptyList()
        val lim = o.getJSONArray("limits")
        for (k in 0 until lim.length() step 2) {
            val v = lim.getDouble(k + 1)
            r.limit.fill(if (v == 0.0) Double.NaN else v, lim.getInt(k), r.limit.size)
        }
        return Trip(
            placeOf(o.getJSONObject("dest")), o.getLong("depart"), r,
            o.getJSONArray("pois").let { a ->
                a.list { i -> a.getJSONArray(i).let { Poi(it.getDouble(0), it.getDouble(1), it.getDouble(2), it.getDouble(3), it.getString(4), it.getBoolean(5), it.getBoolean(6)) } }
            },
            o.getJSONArray("towns").let { a ->
                a.list { i -> a.getJSONArray(i).let { Town(it.getDouble(0), it.getDouble(1), it.getString(2), it.getInt(3)) } }
            },
            o.getJSONArray("wx").let { a ->
                a.list { i ->
                    val w = a.getJSONObject(i)
                    val t = w.getJSONArray("t")
                    val h = w.getJSONArray("h")
                    WxPoint(w.getDouble("km"), w.getString("name"), w.getInt("off"), LongArray(t.length()) { t.getLong(it) },
                        h.list { j ->
                            h.optJSONArray(j)?.let {
                                Wx(it.getInt(0), it.getDouble(1), it.getDouble(2), it.getDouble(3), it.getDouble(4),
                                    it.getDouble(5), it.getDouble(6), it.getDouble(7), it.getDouble(8), it.getBoolean(9))
                            }
                        })
                }
            },
            o.getLong("wxAt"),
            o.getJSONArray("gaps").let { a -> a.list { a.getString(it) } },
            // Trips saved by older versions don't have this.
            o.optJSONArray("vias")?.let { a ->
                a.list { i -> a.getJSONArray(i).let { Via(it.getString(0), it.getDouble(1), it.getDouble(2), it.getBoolean(3), it.getDouble(4), kind(it.optString(5))) } }
            } ?: emptyList(),
            o.optLong("by"),
            o.optJSONArray("skips")?.let { a ->
                a.list { i -> a.getJSONArray(i).let { Skip(it.getDouble(0), it.getDouble(1), it.getDouble(2), it.getBoolean(3), it.getBoolean(4)) } }
            } ?: emptyList(),
            o.optJSONObject("roads")?.let { p ->
                RoadReport(p.getLong("at"), p.getJSONArray("l").let { a ->
                    a.list { i ->
                        val it = a.getJSONArray(i)
                        val more = it.getJSONArray(4)
                        Road(it.getDouble(0), it.getDouble(1), Risk.valueOf(it.getString(2)), it.getString(3), more.list { k -> more.getString(k) },
                            it.getString(5), it.getLong(6), it.getBoolean(7))
                    }
                }, p.getJSONArray("missing").let { a -> a.list { k -> a.getString(k) } })
            },
        )
    }
}

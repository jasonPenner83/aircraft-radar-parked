package com.jason.aircraftradar;

import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.Locale;

/** One aircraft from the ADS-B feed (readsb JSON), plus the trail we've seen it fly. */
final class Aircraft {
    static final int NO_ALT = Integer.MIN_VALUE;

    final String hex;
    String callsign = "";
    String reg = "";
    String type = "";      // ICAO type code, e.g. B738
    String desc = "";      // e.g. BOEING 737-800
    String operator = "";  // ownOp
    String squawk = "";
    String category = "";  // A1..A7, B*, C*
    String emergency = "";
    boolean military;
    boolean onGround;
    int altFt = NO_ALT;    // barometric altitude, feet
    double gsKt = Double.NaN;
    double trackDeg = Double.NaN;
    int vrateFpm;
    double lat, lon;
    long updatedAt;        // SystemClock.elapsedRealtime() of the fix, minus the feed's "seen_pos"

    /** Recent positions, oldest first: {lat, lon}. */
    final ArrayDeque<double[]> trail = new ArrayDeque<>();

    Aircraft(String hex) {
        this.hex = hex;
    }

    /** Fills this aircraft from a readsb "ac" entry. Returns false if it has no position. */
    boolean update(JSONObject o, long now) {
        if (!o.has("lat") || !o.has("lon")) return false;
        double newLat = o.optDouble("lat");
        double newLon = o.optDouble("lon");
        double seenPos = o.optDouble("seen_pos", 0);

        // Remember where it was, for the trail.
        if (updatedAt != 0 && (Math.abs(newLat - lat) > 1e-5 || Math.abs(newLon - lon) > 1e-5)) {
            trail.addLast(new double[]{lat, lon});
            while (trail.size() > 40) trail.removeFirst();
        }
        lat = newLat;
        lon = newLon;
        updatedAt = now - (long) (seenPos * 1000);

        callsign = o.optString("flight", callsign).trim();
        reg = o.optString("r", reg).trim();
        type = o.optString("t", type).trim();
        desc = o.optString("desc", desc).trim();
        operator = o.optString("ownOp", operator).trim();
        squawk = o.optString("squawk", "").trim();
        category = o.optString("category", category).trim();
        emergency = o.optString("emergency", "").trim();
        military = (o.optInt("dbFlags", 0) & 1) != 0;

        Object alt = o.opt("alt_baro");
        if (alt instanceof String && "ground".equalsIgnoreCase((String) alt)) {
            onGround = true;
            altFt = 0;
        } else if (alt instanceof Number) {
            onGround = false;
            altFt = ((Number) alt).intValue();
        } else if (o.opt("alt_geom") instanceof Number) {
            onGround = false;
            altFt = ((Number) o.opt("alt_geom")).intValue();
        }
        gsKt = o.has("gs") ? o.optDouble("gs") : Double.NaN;
        if (o.has("track")) trackDeg = o.optDouble("track");
        else if (o.has("true_heading")) trackDeg = o.optDouble("true_heading");
        if (o.has("baro_rate")) vrateFpm = o.optInt("baro_rate");
        else if (o.has("geom_rate")) vrateFpm = o.optInt("geom_rate");
        else vrateFpm = 0;
        return true;
    }

    /** Where it should be now, by dead reckoning from the last fix (capped at 30 s). */
    double[] predict(long now) {
        if (Double.isNaN(gsKt) || Double.isNaN(trackDeg) || onGround) return new double[]{lat, lon};
        double secs = Math.min(30, Math.max(0, (now - updatedAt) / 1000.0));
        double nm = gsKt * secs / 3600.0;
        return Geo.offset(lat, lon, trackDeg, nm);
    }

    String label() {
        if (!callsign.isEmpty()) return callsign;
        if (!reg.isEmpty()) return reg;
        return hex.toUpperCase(Locale.US);
    }

    boolean isEmergency() {
        return "7500".equals(squawk) || "7600".equals(squawk) || "7700".equals(squawk)
                || (!emergency.isEmpty() && !"none".equalsIgnoreCase(emergency));
    }

    boolean isHelicopter() {
        return "A7".equals(category);
    }

    String altitudeText() {
        if (onGround) return "GND";
        if (altFt == NO_ALT) return "—";
        if (altFt >= 18000) return String.format(Locale.US, "FL%03d", Math.round(altFt / 100f));
        return String.format(Locale.US, "%,d ft", altFt);
    }

    String squawkMeaning() {
        switch (squawk) {
            case "7500": return "HIJACK";
            case "7600": return "RADIO FAILURE";
            case "7700": return "EMERGENCY";
            default: return "";
        }
    }
}

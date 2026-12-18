package com.jason.aircraftradar;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

/**
 * Network calls. Live positions come from free community ADS-B feeds (airplanes.live, with
 * adsb.lol as a fallback; both serve the same readsb JSON). Routes, owners and photos come from
 * adsbdb.com. None of them need a key; all are free for personal, non-commercial use.
 */
final class Net {
    static final String UA = "AircraftRadar/1.0 (Android; personal)";

    private Net() {}

    /** Result of one live poll. */
    static final class Feed {
        final JSONArray aircraft;
        final String source;

        Feed(JSONArray aircraft, String source) {
            this.aircraft = aircraft;
            this.source = source;
        }
    }

    static Feed fetchNearby(double lat, double lon, int radiusNm) throws IOException {
        int r = Math.max(5, Math.min(250, radiusNm));
        String la = String.format(Locale.US, "%.4f", lat);
        String lo = String.format(Locale.US, "%.4f", lon);
        IOException first;
        try {
            return new Feed(parseAc(get("https://api.airplanes.live/v2/point/" + la + "/" + lo + "/" + r)),
                    "airplanes.live");
        } catch (IOException e) {
            first = e;
        }
        try {
            return new Feed(parseAc(get("https://api.adsb.lol/v2/lat/" + la + "/lon/" + lo + "/dist/" + r)),
                    "adsb.lol");
        } catch (IOException e) {
            throw new IOException(first.getMessage() + " / " + e.getMessage());
        }
    }

    private static JSONArray parseAc(String body) throws IOException {
        try {
            JSONObject o = new JSONObject(body);
            JSONArray ac = o.optJSONArray("ac");
            if (ac == null) ac = o.optJSONArray("aircraft");
            return ac == null ? new JSONArray() : ac;
        } catch (Exception e) {
            throw new IOException("bad feed data");
        }
    }

    /** Route, airline, owner and photo for one aircraft. Fields are "" when unknown. */
    static final class Info {
        String airline = "";
        String fromCode = "", fromCity = "", fromName = "";
        String toCode = "", toCity = "", toName = "";
        double toLat = Double.NaN, toLon = Double.NaN;
        String manufacturer = "", typeName = "", owner = "", country = "";
        String photoUrl = "", photoThumbUrl = "";
        Bitmap photo;
    }

    static Info lookup(String hex, String callsign) {
        Info info = new Info();
        String url = "https://api.adsbdb.com/v0/aircraft/" + hex.toUpperCase(Locale.US);
        if (callsign != null && !callsign.isEmpty()) url += "?callsign=" + callsign.trim();
        try {
            JSONObject resp = new JSONObject(get(url)).optJSONObject("response");
            if (resp == null) return info;
            JSONObject a = resp.optJSONObject("aircraft");
            if (a != null) {
                info.manufacturer = str(a, "manufacturer");
                info.typeName = str(a, "type");
                info.owner = str(a, "registered_owner");
                info.country = str(a, "registered_owner_country_name");
                info.photoUrl = str(a, "url_photo");
                info.photoThumbUrl = str(a, "url_photo_thumbnail");
            }
            JSONObject r = resp.optJSONObject("flightroute");
            if (r != null) {
                JSONObject al = r.optJSONObject("airline");
                if (al != null) info.airline = str(al, "name");
                JSONObject o = r.optJSONObject("origin");
                if (o != null) {
                    info.fromCode = code(o);
                    info.fromCity = str(o, "municipality");
                    info.fromName = str(o, "name");
                }
                JSONObject d = r.optJSONObject("destination");
                if (d != null) {
                    info.toCode = code(d);
                    info.toCity = str(d, "municipality");
                    info.toName = str(d, "name");
                    info.toLat = d.optDouble("latitude", Double.NaN);
                    info.toLon = d.optDouble("longitude", Double.NaN);
                }
            }
        } catch (Exception ignored) {
            // 404 = unknown aircraft/callsign; just show what the live feed has.
        }
        String photo = !info.photoUrl.isEmpty() ? info.photoUrl : info.photoThumbUrl;
        if (!photo.isEmpty()) {
            try {
                byte[] bytes = getBytes(photo, 4_000_000);
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                int sample = 1;
                while (opts.outWidth / (sample * 2) >= 640) sample *= 2;
                opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                info.photo = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            } catch (Exception ignored) {
                // no photo
            }
        }
        return info;
    }

    private static String code(JSONObject airport) {
        String iata = str(airport, "iata_code");
        return iata.isEmpty() ? str(airport, "icao_code") : iata;
    }

    private static String str(JSONObject o, String key) {
        if (o.isNull(key)) return "";
        return o.optString(key, "").trim();
    }

    static String get(String url) throws IOException {
        return new String(getBytes(url, 8_000_000), java.nio.charset.StandardCharsets.UTF_8);
    }

    static byte[] getBytes(String url, int maxBytes) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "application/json, image/*, */*");
        try {
            int code = c.getResponseCode();
            if (code < 200 || code > 299) throw new IOException(host(url) + " answered " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > maxBytes) throw new IOException("response too large");
                }
                return out.toByteArray();
            }
        } catch (IOException e) {
            String m = e.getMessage();
            throw new IOException(m != null && m.contains(host(url)) ? m : host(url) + ": " + e.getClass().getSimpleName());
        } finally {
            c.disconnect();
        }
    }

    private static String host(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return url;
        }
    }
}

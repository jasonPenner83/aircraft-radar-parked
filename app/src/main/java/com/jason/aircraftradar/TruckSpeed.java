package com.jason.aircraftradar;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.URL;

/**
 * The truck's own speed, read from aa-proxy-rs on the Pi (GET http://10.0.0.1/speed, which needs
 * collect_speed = true in aa-proxy's config). Parked apps can't read car sensors themselves.
 *
 * The request goes out on the Pi's Wi-Fi Network object, because the phone's default route is
 * cellular while Android Auto runs. Anything other than a fresh number (Pi unreachable, 204 "no
 * speed data yet", bad reply) counts as "no speed", and the app then treats the truck as parked.
 */
final class TruckSpeed {
    static final String PI = "10.0.0.1";

    /** Latest reading: km/h, or NaN when there is none. */
    static final class Reading {
        final double kmh;
        final String detail;

        Reading(double kmh, String detail) {
            this.kmh = kmh;
            this.detail = detail;
        }
    }

    private TruckSpeed() {}

    /** Blocking; call off the main thread. */
    static Reading read(Context ctx) {
        Network net = piNetwork(ctx);
        if (net == null) return new Reading(Double.NaN, "phone not on the Pi's Wi-Fi");
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) net.openConnection(new URL("http://" + PI + "/speed"));
            c.setConnectTimeout(1500);
            c.setReadTimeout(1500);
            c.setUseCaches(false);
            int code = c.getResponseCode();
            if (code == 204) return new Reading(Double.NaN, "Pi has no speed (collect_speed off?)");
            if (code != 200) return new Reading(Double.NaN, "Pi answered " + code);
            String body;
            try (InputStream in = c.getInputStream()) {
                body = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            // {"speed": <speed_e3>} where speed_e3 is metres per second x 1000.
            double e3 = new JSONObject(body).optDouble("speed", Double.NaN);
            if (Double.isNaN(e3)) return new Reading(Double.NaN, "Pi sent no speed");
            return new Reading(e3 / 1000.0 * 3.6, "truck speed from the Pi");
        } catch (Exception e) {
            return new Reading(Double.NaN, "Pi not reachable");
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** The Wi-Fi network with a 10.0.0.x address (the Pi's hotspot), else null. */
    @SuppressWarnings("deprecation")
    private static Network piNetwork(Context ctx) {
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        if (cm == null) return null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp == null) continue;
            for (LinkAddress la : lp.getLinkAddresses()) {
                if (la.getAddress() instanceof Inet4Address
                        && la.getAddress().getHostAddress() != null
                        && la.getAddress().getHostAddress().startsWith("10.0.0.")) {
                    return n;
                }
            }
        }
        return null;
    }
}

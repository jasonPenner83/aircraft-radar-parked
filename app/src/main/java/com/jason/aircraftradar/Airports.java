package com.jason.aircraftradar;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Airports, runways and radio frequencies from OurAirports (public domain), bundled as assets
 * by tools/make_airport_data.py. Loaded once in the background.
 */
final class Airports {
    static final class Airport {
        String ident, name, city, country, iata;
        char kind; // L large, M medium, S small, W seaplane base
        double lat, lon;
        int elevFt;
        boolean scheduled;
        List<Runway> runways = Collections.emptyList();

        String code() {
            return !iata.isEmpty() && kind != 'S' ? ident + " / " + iata : ident;
        }

        String shortCode() {
            return ident;
        }

        String kindText() {
            switch (kind) {
                case 'L': return "Large airport";
                case 'M': return "Medium airport";
                case 'W': return "Seaplane base";
                default: return "Small airport";
            }
        }
    }

    static final class Runway {
        String le, he, surface;
        int lengthFt, widthFt;
        boolean lighted;
        double leLat = Double.NaN, leLon = Double.NaN, heLat = Double.NaN, heLon = Double.NaN;

        boolean hasEnds() {
            return !Double.isNaN(leLat) && !Double.isNaN(heLat);
        }
    }

    static final class Freq {
        String type, desc;
        String mhz;
    }

    private final List<Airport> all = new ArrayList<>();
    private final Map<String, Airport> byIdent = new HashMap<>();
    private Map<String, List<Freq>> freqs;
    private final Context app;

    private Airports(Context ctx) {
        app = ctx.getApplicationContext();
    }

    /** Blocking; call off the main thread. */
    static Airports load(Context ctx) throws Exception {
        Airports a = new Airports(ctx);
        try (BufferedReader r = open(ctx, "airports.tsv")) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split("\t", -1);
                if (f.length < 10) continue;
                Airport ap = new Airport();
                ap.ident = f[0];
                ap.kind = f[1].isEmpty() ? 'S' : f[1].charAt(0);
                ap.name = f[2];
                ap.lat = Double.parseDouble(f[3]);
                ap.lon = Double.parseDouble(f[4]);
                ap.elevFt = parseInt(f[5]);
                ap.city = f[6];
                ap.country = f[7];
                ap.iata = f[8];
                ap.scheduled = "1".equals(f[9]);
                a.all.add(ap);
                a.byIdent.put(ap.ident, ap);
            }
        }
        try (BufferedReader r = open(ctx, "runways.tsv")) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split("\t", -1);
                if (f.length < 11) continue;
                Airport ap = a.byIdent.get(f[0]);
                if (ap == null) continue;
                Runway rw = new Runway();
                rw.le = f[1];
                rw.he = f[2];
                rw.lengthFt = parseInt(f[3]);
                rw.widthFt = parseInt(f[4]);
                rw.surface = f[5];
                rw.lighted = "1".equals(f[6]);
                rw.leLat = parseD(f[7]);
                rw.leLon = parseD(f[8]);
                rw.heLat = parseD(f[9]);
                rw.heLon = parseD(f[10]);
                if (ap.runways.isEmpty()) ap.runways = new ArrayList<>();
                ap.runways.add(rw);
            }
        }
        return a;
    }

    private static BufferedReader open(Context ctx, String name) throws Exception {
        return new BufferedReader(new InputStreamReader(ctx.getAssets().open(name), StandardCharsets.UTF_8), 64 * 1024);
    }

    private static int parseInt(String s) {
        try {
            return (int) Math.round(Double.parseDouble(s));
        } catch (Exception e) {
            return 0;
        }
    }

    private static double parseD(String s) {
        try {
            return s.isEmpty() ? Double.NaN : Double.parseDouble(s);
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    /** Airports within [nm] of a point, filtered by size for the zoom level. */
    List<Airport> near(double lat, double lon, double nm, double rangeNm) {
        List<Airport> out = new ArrayList<>();
        double dLat = nm / 60.0;
        double dLon = nm / (60.0 * Math.max(0.05, Math.cos(Math.toRadians(lat))));
        for (Airport ap : all) {
            if (Math.abs(ap.lat - lat) > dLat) continue;
            double dl = Math.abs(ap.lon - lon);
            if (dl > 180) dl = 360 - dl;
            if (dl > dLon) continue;
            if (!showAt(ap, rangeNm)) continue;
            out.add(ap);
        }
        return out;
    }

    /** Big airports always; medium below 100 nm range; small fields only when zoomed in. */
    static boolean showAt(Airport ap, double rangeNm) {
        switch (ap.kind) {
            case 'L': return true;
            case 'M': return rangeNm <= 100;
            default: return rangeNm <= (ap.scheduled ? 45 : 25);
        }
    }

    /** Radio frequencies for one airport (file is read the first time it's needed). */
    synchronized List<Freq> freqs(String ident) {
        if (freqs == null) {
            freqs = new HashMap<>();
            try (BufferedReader r = open(app, "freqs.tsv")) {
                String line;
                while ((line = r.readLine()) != null) {
                    String[] f = line.split("\t", -1);
                    if (f.length < 4) continue;
                    Freq fr = new Freq();
                    fr.type = f[1];
                    fr.desc = f[2];
                    fr.mhz = f[3];
                    List<Freq> l = freqs.get(f[0]);
                    if (l == null) freqs.put(f[0], l = new ArrayList<>());
                    l.add(fr);
                }
            } catch (Exception ignored) {
            }
        }
        List<Freq> l = freqs.get(ident);
        return l == null ? Collections.emptyList() : l;
    }
}

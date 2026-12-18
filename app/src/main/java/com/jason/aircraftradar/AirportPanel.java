package com.jason.aircraftradar;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/** Details for a tapped airport: weather, runways, radio frequencies, nearby traffic, ATC. */
final class AirportPanel extends FrameLayout {
    static final int BLUE = 0xFF8FC3FF;
    private static final Typeface MONO = Typeface.create("monospace", Typeface.NORMAL);
    private static final Typeface MONO_BOLD = Typeface.create("monospace", Typeface.BOLD);

    private final float dp;
    private final TextView code, name, place, category, vDist, vBearing, vElev, vRunways;
    private final TextView wxWind, wxVis, wxTemp, wxPress, wxClouds, wxRaw, wxNote;
    private final LinearLayout runwayList, freqList;
    private final TextView traffic;
    private Airports.Airport shown;

    interface Actions {
        void onClose();

        void onListen(Airports.Airport ap);
    }

    AirportPanel(Context ctx, Actions actions) {
        super(ctx);
        dp = getResources().getDisplayMetrics().density;
        GradientDrawable bgd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF20A1420, 0xF205090F});
        bgd.setStroke((int) dp, 0xFF2B5C8F);
        setBackground(bgd);

        ScrollView scroll = new ScrollView(ctx);
        addView(scroll, new LayoutParams(-1, -1));
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (14 * dp);
        col.setPadding(pad, pad, pad, pad);
        scroll.addView(col);

        View accent = new View(ctx);
        accent.setBackgroundColor(BLUE);
        col.addView(accent, new LinearLayout.LayoutParams(-1, (int) (3 * dp)));

        code = text(26, BLUE, MONO_BOLD);
        code.setPadding(0, (int) (6 * dp), (int) (36 * dp), 0);
        col.addView(code);
        name = text(14, Color.WHITE, MONO_BOLD);
        col.addView(name);
        place = text(12, 0xFF9CC4EE, MONO);
        col.addView(place);

        category = text(15, Color.WHITE, MONO_BOLD);
        category.setGravity(Gravity.CENTER);
        category.setPadding(pad, (int) (6 * dp), pad, (int) (6 * dp));
        col.addView(category, margins(-1, 8));

        // Listen to ATC.
        TextView listen = text(16, 0xFF06121F, MONO_BOLD);
        listen.setText("🎧  LISTEN TO ATC");
        listen.setGravity(Gravity.CENTER);
        listen.setPadding(pad, (int) (12 * dp), pad, (int) (12 * dp));
        GradientDrawable lb = new GradientDrawable();
        lb.setColor(BLUE);
        lb.setCornerRadius(24 * dp);
        listen.setBackground(lb);
        listen.setOnClickListener(v -> {
            if (shown != null) actions.onListen(shown);
        });
        col.addView(listen, margins(-1, 10));

        vDist = stat(col, "FROM YOU", "BEARING");
        vBearing = lastRight;
        vElev = stat(col, "ELEVATION", "RUNWAYS");
        vRunways = lastRight;

        col.addView(header("WEATHER (METAR)"));
        wxNote = text(11, 0xFF6F9CC9, MONO);
        col.addView(wxNote);
        wxWind = stat(col, "WIND", "VISIBILITY");
        wxVis = lastRight;
        wxTemp = stat(col, "TEMPERATURE", null);
        wxPress = stat(col, "PRESSURE", null);
        wxClouds = stat(col, "CLOUDS", null);
        wxRaw = text(11, 0xFF9CC4EE, MONO);
        col.addView(wxRaw, margins(-1, 6));

        col.addView(header("TRAFFIC NEARBY"));
        traffic = text(13, Color.WHITE, MONO);
        col.addView(traffic);

        col.addView(header("RUNWAYS"));
        runwayList = new LinearLayout(ctx);
        runwayList.setOrientation(LinearLayout.VERTICAL);
        col.addView(runwayList);

        col.addView(header("FREQUENCIES"));
        freqList = new LinearLayout(ctx);
        freqList.setOrientation(LinearLayout.VERTICAL);
        col.addView(freqList);

        TextView credit = text(9.5f, 0xFF3F6F9F, MONO);
        credit.setText("Airports: OurAirports · Weather: aviationweather.gov · ATC audio: LiveATC.net");
        col.addView(credit, margins(-1, 14));

        TextView close = text(20, BLUE, MONO_BOLD);
        close.setText("✕");
        close.setGravity(Gravity.CENTER);
        GradientDrawable cb = new GradientDrawable();
        cb.setShape(GradientDrawable.OVAL);
        cb.setColor(0xCC0A1420);
        cb.setStroke((int) (1.5f * dp), 0xFF2B5C8F);
        close.setBackground(cb);
        close.setOnClickListener(v -> actions.onClose());
        LayoutParams xlp = new LayoutParams((int) (44 * dp), (int) (44 * dp), Gravity.TOP | Gravity.END);
        xlp.setMargins(0, (int) (8 * dp), (int) (8 * dp), 0);
        addView(close, xlp);
    }

    private TextView lastRight;

    private LinearLayout.LayoutParams margins(int w, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, -2);
        lp.topMargin = (int) (topDp * dp);
        return lp;
    }

    private TextView header(String t) {
        TextView h = text(11, BLUE, MONO_BOLD);
        h.setText("── " + t + " ──");
        h.setPadding(0, (int) (16 * dp), 0, (int) (2 * dp));
        return h;
    }

    private TextView stat(LinearLayout parent, String leftLabel, String rightLabel) {
        LinearLayout row = new LinearLayout(getContext());
        parent.addView(row, margins(-1, 8));
        TextView left = cell(row, leftLabel);
        lastRight = rightLabel == null ? null : cell(row, rightLabel);
        return left;
    }

    private TextView cell(LinearLayout row, String labelText) {
        LinearLayout c = new LinearLayout(getContext());
        c.setOrientation(LinearLayout.VERTICAL);
        TextView l = text(10, 0xFF5F8FBF, MONO);
        l.setText(labelText);
        TextView v = text(15, Color.WHITE, MONO_BOLD);
        c.addView(l);
        c.addView(v);
        row.addView(c, new LinearLayout.LayoutParams(0, -2, 1));
        return v;
    }

    private TextView text(float sp, int color, Typeface tf) {
        TextView t = new TextView(getContext());
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        return t;
    }

    Airports.Airport shown() {
        return shown;
    }

    void show(Airports.Airport ap, List<Airports.Freq> freqs) {
        shown = ap;
        code.setText(ap.code());
        name.setText(ap.name);
        String loc = ap.city.isEmpty() ? ap.country : ap.city + ", " + ap.country;
        place.setText(loc + " · " + ap.kindText() + (ap.scheduled ? " · airline service" : ""));
        vElev.setText(String.format(Locale.US, "%,d ft", ap.elevFt));
        vRunways.setText(String.valueOf(ap.runways.size()));

        runwayList.removeAllViews();
        if (ap.runways.isEmpty()) runwayList.addView(line("No runway data", 0xFF9CC4EE));
        for (Airports.Runway r : ap.runways) {
            String id = r.le + (r.he.isEmpty() ? "" : "/" + r.he);
            String dims = r.lengthFt > 0 ? String.format(Locale.US, "%,d × %d ft", r.lengthFt, r.widthFt) : "";
            runwayList.addView(line(String.format(Locale.US, "%-7s %s\n        %s%s", id, dims,
                    surface(r.surface), r.lighted ? " · lit" : ""), Color.WHITE));
        }

        freqList.removeAllViews();
        if (freqs.isEmpty()) freqList.addView(line("No frequencies on file", 0xFF9CC4EE));
        for (Airports.Freq f : freqs) {
            String desc = f.desc.equalsIgnoreCase(f.type) ? "" : "  " + f.desc;
            freqList.addView(line(String.format(Locale.US, "%-6s %8s%s", f.type, f.mhz, desc), Color.WHITE));
        }

        category.setVisibility(GONE);
        wxNote.setText("Loading weather…");
        wxWind.setText("—");
        wxVis.setText("—");
        wxTemp.setText("—");
        wxPress.setText("—");
        wxClouds.setText("—");
        wxRaw.setText("");
    }

    private TextView line(String t, int color) {
        TextView v = text(12.5f, color, MONO);
        v.setText(t);
        v.setPadding(0, (int) (3 * dp), 0, (int) (3 * dp));
        return v;
    }

    private static String surface(String s) {
        String u = s.toUpperCase(Locale.US);
        if (u.startsWith("ASP")) return "Asphalt";
        if (u.startsWith("CON")) return "Concrete";
        if (u.startsWith("GRS") || u.startsWith("TURF") || u.startsWith("GRASS")) return "Grass";
        if (u.startsWith("GRV") || u.startsWith("GRAVEL")) return "Gravel";
        if (u.startsWith("WATER") || u.equals("WAT")) return "Water";
        if (u.startsWith("DIRT")) return "Dirt";
        if (u.startsWith("SNOW") || u.startsWith("ICE")) return "Snow/ice";
        return s.isEmpty() ? "Unknown surface" : s;
    }

    void showLive(double myLat, double myLon, String trafficText) {
        if (shown == null) return;
        if (!Double.isNaN(myLat)) {
            double nm = Geo.distanceNm(myLat, myLon, shown.lat, shown.lon);
            double brg = Geo.bearing(myLat, myLon, shown.lat, shown.lon);
            vDist.setText(String.format(Locale.US, "%.1f nm\n%.1f km", nm, nm * 1.852));
            vBearing.setText(String.format(Locale.US, "%03d° %s", Math.round(brg) % 360, Geo.compass(brg)));
        }
        traffic.setText(trafficText);
    }

    void setMetar(Airports.Airport ap, Net.Metar m) {
        if (ap != shown) return;
        if (m == null) {
            wxNote.setText("No weather report for " + ap.ident);
            return;
        }
        long mins = m.obsTimeSec > 0 ? Math.max(0, (System.currentTimeMillis() / 1000 - m.obsTimeSec) / 60) : -1;
        wxNote.setText(mins >= 0 ? "Observed " + mins + " min ago" : "");
        wxWind.setText(m.wind.isEmpty() ? "—" : m.wind);
        wxVis.setText(m.visibility.isEmpty() ? "—" : m.visibility);
        wxTemp.setText(m.temp.isEmpty() ? "—" : m.temp);
        wxPress.setText(m.pressure.isEmpty() ? "—" : m.pressure);
        wxClouds.setText(m.clouds.isEmpty() ? "Clear" : m.clouds);
        wxRaw.setText(m.raw);
        if (!m.category.isEmpty()) {
            int c;
            String meaning;
            switch (m.category) {
                case "VFR": c = 0xFF2E7D32; meaning = "good visibility"; break;
                case "MVFR": c = 0xFF1565C0; meaning = "marginal"; break;
                case "IFR": c = 0xFFC62828; meaning = "low cloud / poor visibility"; break;
                case "LIFR": c = 0xFFAD1457; meaning = "very low cloud / visibility"; break;
                default: c = 0xFF455A64; meaning = "";
            }
            category.setBackgroundColor(c);
            category.setText(m.category + (meaning.isEmpty() ? "" : " · " + meaning));
            category.setVisibility(VISIBLE);
        }
    }
}

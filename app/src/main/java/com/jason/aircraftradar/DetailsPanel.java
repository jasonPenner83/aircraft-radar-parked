package com.jason.aircraftradar;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

/** Side (landscape) or bottom (portrait) panel with everything known about the tapped aircraft. */
final class DetailsPanel extends FrameLayout {
    private static final Typeface MONO = Typeface.create("monospace", Typeface.NORMAL);
    private static final Typeface MONO_BOLD = Typeface.create("monospace", Typeface.BOLD);

    private final float dp;
    private final TextView callsign, subtitle, alert;
    private final ImageView photo;
    private final TextView photoNote;
    private final FrameLayout photoBox;
    private final TextView fromCode, toCode, fromCity, toCity, routeNote;
    private final LinearLayout routeBox;
    private final TextView vAlt, vVs, vSpeed, vTrack, vDist, vBearing, vSquawk, vType, vReg, vHex, vOwner, vCountry;
    private final View accent;
    private String shownKey = "";

    DetailsPanel(Context ctx, Runnable onClose) {
        super(ctx);
        dp = getResources().getDisplayMetrics().density;
        GradientDrawable bgd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF20B1A16, 0xF2050B0A});
        bgd.setStroke((int) (1 * dp), 0xFF1C6B50);
        setBackground(bgd);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (14 * dp);
        col.setPadding(pad, pad, pad, pad);
        scroll.addView(col);

        accent = new View(ctx);
        col.addView(accent, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (int) (3 * dp)));

        callsign = text(ctx, 28, Color.WHITE, MONO_BOLD);
        callsign.setPadding(0, (int) (6 * dp), (int) (36 * dp), 0);
        col.addView(callsign);
        subtitle = text(ctx, 13, 0xFF9FE8C9, MONO);
        col.addView(subtitle);

        alert = text(ctx, 15, Color.WHITE, MONO_BOLD);
        alert.setGravity(Gravity.CENTER);
        alert.setPadding(pad, (int) (6 * dp), pad, (int) (6 * dp));
        alert.setBackgroundColor(0xFFC62828);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.topMargin = (int) (8 * dp);
        col.addView(alert, alp);

        // Photo
        photoBox = new FrameLayout(ctx);
        GradientDrawable pb = new GradientDrawable();
        pb.setColor(0xFF0E201B);
        pb.setCornerRadius(10 * dp);
        photoBox.setBackground(pb);
        photoBox.setClipToOutline(true);
        photo = new ImageView(ctx);
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        photoBox.addView(photo, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        photoNote = text(ctx, 11, 0xFF5FBF99, MONO);
        photoNote.setGravity(Gravity.CENTER);
        photoBox.addView(photoNote, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                (int) (150 * dp));
        plp.topMargin = (int) (10 * dp);
        col.addView(photoBox, plp);

        // Route
        routeBox = new LinearLayout(ctx);
        routeBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout codes = new LinearLayout(ctx);
        codes.setGravity(Gravity.CENTER_VERTICAL);
        fromCode = text(ctx, 26, Color.WHITE, MONO_BOLD);
        toCode = text(ctx, 26, Color.WHITE, MONO_BOLD);
        toCode.setGravity(Gravity.END);
        TextView arrow = text(ctx, 20, 0xFF7CFFC4, MONO_BOLD);
        arrow.setText("──✈──");
        arrow.setGravity(Gravity.CENTER);
        codes.addView(fromCode, new LinearLayout.LayoutParams(0, -2, 1));
        codes.addView(arrow, new LinearLayout.LayoutParams(-2, -2));
        codes.addView(toCode, new LinearLayout.LayoutParams(0, -2, 1));
        routeBox.addView(codes);
        LinearLayout cities = new LinearLayout(ctx);
        fromCity = text(ctx, 11, 0xFF9FE8C9, MONO);
        toCity = text(ctx, 11, 0xFF9FE8C9, MONO);
        toCity.setGravity(Gravity.END);
        cities.addView(fromCity, new LinearLayout.LayoutParams(0, -2, 1));
        cities.addView(toCity, new LinearLayout.LayoutParams(0, -2, 1));
        routeBox.addView(cities);
        routeNote = text(ctx, 11, 0xFF5FBF99, MONO);
        routeNote.setGravity(Gravity.CENTER);
        routeBox.addView(routeNote);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = (int) (12 * dp);
        col.addView(routeBox, rlp);

        // Stats
        vAlt = stat(col, "ALTITUDE", "VERT SPEED");
        vVs = lastRight;
        vSpeed = stat(col, "GROUND SPEED", "TRACK");
        vTrack = lastRight;
        vDist = stat(col, "FROM YOU", "BEARING");
        vBearing = lastRight;
        vType = stat(col, "TYPE", "SQUAWK");
        vSquawk = lastRight;
        vReg = stat(col, "REGISTRATION", "ICAO HEX");
        vHex = lastRight;
        vOwner = stat(col, "OPERATOR / OWNER", null);
        vCountry = stat(col, "REGISTERED IN", null);

        TextView credit = text(ctx, 9.5f, 0xFF3F8F6F, MONO);
        credit.setText("Live: airplanes.live / adsb.lol · Routes & photos: adsbdb.com");
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = (int) (14 * dp);
        col.addView(credit, clp);

        // Close button, top right.
        TextView close = text(ctx, 20, 0xFF7CFFC4, MONO_BOLD);
        close.setText("✕");
        close.setGravity(Gravity.CENTER);
        GradientDrawable cb = new GradientDrawable();
        cb.setShape(GradientDrawable.OVAL);
        cb.setColor(0xCC0B1A16);
        cb.setStroke((int) (1.5f * dp), 0xFF2D8F6A);
        close.setBackground(cb);
        close.setOnClickListener(v -> onClose.run());
        LayoutParams xlp = new LayoutParams((int) (44 * dp), (int) (44 * dp), Gravity.TOP | Gravity.END);
        xlp.setMargins(0, (int) (8 * dp), (int) (8 * dp), 0);
        addView(close, xlp);
    }

    private TextView lastRight;

    private TextView stat(LinearLayout parent, String leftLabel, String rightLabel) {
        LinearLayout row = new LinearLayout(getContext());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = (int) (10 * dp);
        parent.addView(row, lp);
        TextView left = cell(row, leftLabel);
        lastRight = rightLabel == null ? null : cell(row, rightLabel);
        return left;
    }

    private TextView cell(LinearLayout row, String labelText) {
        LinearLayout c = new LinearLayout(getContext());
        c.setOrientation(LinearLayout.VERTICAL);
        TextView l = text(getContext(), 10, 0xFF3FAF85, MONO);
        l.setText(labelText);
        TextView v = text(getContext(), 16, Color.WHITE, MONO_BOLD);
        v.setMaxLines(2);
        v.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(l);
        c.addView(v);
        row.addView(c, new LinearLayout.LayoutParams(0, -2, 1));
        return v;
    }

    private static TextView text(Context ctx, float sp, int color, Typeface tf) {
        TextView t = new TextView(ctx);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        return t;
    }

    /** True if this panel is currently showing [a] with the same callsign (so info is still valid). */
    boolean isShowing(Aircraft a) {
        return a != null && shownKey.equals(key(a));
    }

    static String key(Aircraft a) {
        return a.hex + "|" + a.callsign;
    }

    /** New aircraft selected: reset the slow parts (photo, route) and show "loading". */
    void showLoading(Aircraft a) {
        shownKey = key(a);
        lastInfo = null;
        photo.setImageBitmap(null);
        photoNote.setText("Looking up photo…");
        photoNote.setVisibility(VISIBLE);
        routeBox.setVisibility(VISIBLE);
        fromCode.setText("···");
        toCode.setText("···");
        fromCity.setText("");
        toCity.setText("");
        routeNote.setText("Looking up route…");
        vOwner.setText(a.operator.isEmpty() ? "—" : a.operator);
        vCountry.setText("—");
        subtitle.setText(a.desc.isEmpty() ? a.type : a.desc);
    }

    void showInfo(Aircraft a, Net.Info info) {
        if (info.photo != null) {
            photo.setImageBitmap(info.photo);
            photoNote.setVisibility(GONE);
        } else {
            photoNote.setText("No photo on file");
        }
        if (!info.fromCode.isEmpty() || !info.toCode.isEmpty()) {
            fromCode.setText(info.fromCode.isEmpty() ? "?" : info.fromCode);
            toCode.setText(info.toCode.isEmpty() ? "?" : info.toCode);
            fromCity.setText(info.fromCity.isEmpty() ? info.fromName : info.fromCity);
            toCity.setText(info.toCity.isEmpty() ? info.toName : info.toCity);
            routeNote.setText(info.airline);
        } else {
            fromCode.setText("—");
            toCode.setText("—");
            routeNote.setText("No published route for this callsign");
        }
        String owner = !a.operator.isEmpty() ? a.operator : info.owner;
        vOwner.setText(owner.isEmpty() ? "—" : owner);
        vCountry.setText(info.country.isEmpty() ? "—" : info.country);
        String sub = !info.manufacturer.isEmpty() || !info.typeName.isEmpty()
                ? (info.manufacturer + " " + info.typeName).trim() : (a.desc.isEmpty() ? a.type : a.desc);
        if (!info.airline.isEmpty()) sub = info.airline + " · " + sub;
        subtitle.setText(sub);
        lastInfo = info;
    }

    private Net.Info lastInfo;

    /** Live numbers, refreshed every poll. */
    void showLive(Aircraft a, double myLat, double myLon, long now) {
        int col = RadarView.altitudeColor(a);
        accent.setBackgroundColor(col);
        callsign.setText(a.label());
        callsign.setTextColor(col);

        if (a.isEmergency()) {
            String m = a.squawkMeaning();
            alert.setText("SQUAWK " + a.squawk + (m.isEmpty() ? " · EMERGENCY" : " · " + m));
            alert.setVisibility(VISIBLE);
        } else if (a.military) {
            alert.setText("MILITARY");
            alert.setBackgroundColor(0xFF455A64);
            alert.setVisibility(VISIBLE);
        } else {
            alert.setVisibility(GONE);
        }
        if (a.isEmergency()) alert.setBackgroundColor(0xFFC62828);

        vAlt.setText(a.altitudeText() + (a.altFt != Aircraft.NO_ALT && !a.onGround
                ? String.format(Locale.US, "\n%,d m", Math.round(a.altFt * 0.3048)) : ""));
        vVs.setText(a.vrateFpm == 0 ? "level" : String.format(Locale.US, "%s%,d fpm",
                a.vrateFpm > 0 ? "▲ " : "▼ ", Math.abs(a.vrateFpm)));
        vSpeed.setText(Double.isNaN(a.gsKt) ? "—" : String.format(Locale.US, "%d kt\n%d km/h",
                Math.round(a.gsKt), Math.round(a.gsKt * 1.852)));
        vTrack.setText(Double.isNaN(a.trackDeg) ? "—" : String.format(Locale.US, "%03d° %s",
                Math.round(a.trackDeg) % 360, Geo.compass(a.trackDeg)));
        double[] ll = a.predict(now);
        if (!Double.isNaN(myLat)) {
            double nm = Geo.distanceNm(myLat, myLon, ll[0], ll[1]);
            double brg = Geo.bearing(myLat, myLon, ll[0], ll[1]);
            vDist.setText(String.format(Locale.US, "%.1f nm\n%.1f km", nm, nm * 1.852));
            vBearing.setText(String.format(Locale.US, "%03d° %s", Math.round(brg) % 360, Geo.compass(brg)));
        } else {
            vDist.setText("—");
            vBearing.setText("—");
        }
        vSquawk.setText(a.squawk.isEmpty() ? "—" : a.squawk);
        vType.setText(a.type.isEmpty() ? "—" : a.type);
        vReg.setText(a.reg.isEmpty() ? "—" : a.reg);
        vHex.setText(a.hex.toUpperCase(Locale.US));

        if (lastInfo != null && !Double.isNaN(lastInfo.toLat) && !a.onGround) {
            double togo = Geo.distanceNm(ll[0], ll[1], lastInfo.toLat, lastInfo.toLon);
            String base = lastInfo.airline.isEmpty() ? "" : lastInfo.airline + " · ";
            String eta = "";
            if (!Double.isNaN(a.gsKt) && a.gsKt > 60) {
                long mins = Math.round(togo / a.gsKt * 60);
                eta = String.format(Locale.US, " · ~%dh%02d", mins / 60, mins % 60);
            }
            routeNote.setText(String.format(Locale.US, "%s%,d nm to go%s", base, Math.round(togo), eta));
        }
    }

    void clearInfo() {
        lastInfo = null;
    }

    void setPhotoHeight(int px) {
        photoBox.getLayoutParams().height = px;
        photoBox.requestLayout();
    }
}

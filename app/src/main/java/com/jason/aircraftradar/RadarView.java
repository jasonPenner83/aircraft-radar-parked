package com.jason.aircraftradar;

import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * The radar scope: range rings, compass, a rotating sweep, and every aircraft drawn as a plane
 * pointing along its track, coloured by altitude, with a fading trail. Positions are dead-reckoned
 * between polls so planes glide instead of jumping. Tap a plane to select it; pinch to zoom.
 */
final class RadarView extends View {
    interface Listener {
        void onAircraftTapped(Aircraft a); // null = tapped empty sky

        void onAirportTapped(Airports.Airport ap);

        void onRangeChanged(double rangeNm);
    }

    static final double[] RANGES = {2, 5, 10, 20, 40, 80, 160, 250};
    private static final float SWEEP_DEG_PER_SEC = 72f; // one turn every 5 s, like the poll rate

    private final float dp;
    private Listener listener;

    // State
    private final List<Aircraft> aircraft = new ArrayList<>();
    private Aircraft selected;
    private final List<Airports.Airport> airports = new ArrayList<>();
    private Airports.Airport selectedAirport;
    private double centerLat = Double.NaN, centerLon = Double.NaN;
    private double rangeNm = 20;
    private boolean headingUp;
    private double heading; // own heading, degrees true
    private String status = "";
    private boolean stale;

    // Geometry for this frame
    private float cx, cy, radius;

    // Paints
    private final Paint bg = new Paint();
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringFaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cardinal = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sweepFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sweepLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint plane = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint planeEdge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trail = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint subLabel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint vector = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hud = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hudSmall = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint me = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint apRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint apRunway = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint apLabel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint apSel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path planePath = new Path();
    private final Path heliPath = new Path();
    private final Path tmpPath = new Path();
    private final Matrix matrix = new Matrix();
    private final float[] hsv = new float[3];

    private SweepGradient sweepShader;
    private final GestureDetector taps;
    private final ScaleGestureDetector pinch;

    RadarView(Context ctx) {
        super(ctx);
        dp = getResources().getDisplayMetrics().density;

        Typeface mono = Typeface.create("monospace", Typeface.NORMAL);
        Typeface monoBold = Typeface.create("monospace", Typeface.BOLD);

        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.4f * dp);
        ring.setColor(0xFF1C6B50);
        ringFaint.setStyle(Paint.Style.STROKE);
        ringFaint.setStrokeWidth(1f * dp);
        ringFaint.setColor(0x5530A070);
        ringFaint.setPathEffect(new DashPathEffect(new float[]{3 * dp, 6 * dp}, 0));
        tick.setStyle(Paint.Style.STROKE);
        tick.setColor(0xFF2D8F6A);
        tick.setStrokeWidth(1f * dp);
        ringText.setColor(0xFF3FAF85);
        ringText.setTextSize(10 * dp);
        ringText.setTypeface(mono);
        cardinal.setColor(0xFF7CFFC4);
        cardinal.setTextSize(14 * dp);
        cardinal.setTypeface(monoBold);
        cardinal.setTextAlign(Paint.Align.CENTER);

        sweepLine.setStrokeWidth(2f * dp);
        sweepLine.setColor(0xFF8CFFD0);
        sweepLine.setStrokeCap(Paint.Cap.ROUND);

        plane.setStyle(Paint.Style.FILL);
        planeEdge.setStyle(Paint.Style.STROKE);
        planeEdge.setStrokeWidth(1f * dp);
        planeEdge.setColor(0xCC000000);
        halo.setStyle(Paint.Style.FILL);
        halo.setMaskFilter(new BlurMaskFilter(10 * dp, BlurMaskFilter.Blur.NORMAL));
        trail.setStyle(Paint.Style.FILL);

        label.setTextSize(11.5f * dp);
        label.setTypeface(monoBold);
        label.setColor(Color.WHITE);
        subLabel.setTextSize(10f * dp);
        subLabel.setTypeface(mono);
        labelShadow.set(label);
        labelShadow.setColor(0xDD000000);
        labelShadow.setStyle(Paint.Style.STROKE);
        labelShadow.setStrokeWidth(3 * dp);

        selRing.setStyle(Paint.Style.STROKE);
        selRing.setStrokeWidth(2f * dp);
        selRing.setColor(0xFFFFFFFF);
        selLine.setStyle(Paint.Style.STROKE);
        selLine.setStrokeWidth(1.2f * dp);
        selLine.setColor(0x99FFFFFF);
        selLine.setPathEffect(new DashPathEffect(new float[]{6 * dp, 5 * dp}, 0));
        vector.setStyle(Paint.Style.STROKE);
        vector.setStrokeWidth(1.5f * dp);
        vector.setStrokeCap(Paint.Cap.ROUND);

        hud.setColor(0xFF7CFFC4);
        hud.setTextSize(13 * dp);
        hud.setTypeface(monoBold);
        hudSmall.setColor(0xFF3FAF85);
        hudSmall.setTextSize(10.5f * dp);
        hudSmall.setTypeface(mono);
        me.setStyle(Paint.Style.FILL);
        apRing.setStyle(Paint.Style.STROKE);
        apRing.setStrokeWidth(1.6f * dp);
        apRing.setColor(0xCC8FC3FF);
        apRunway.setStyle(Paint.Style.STROKE);
        apRunway.setStrokeCap(Paint.Cap.BUTT);
        apRunway.setColor(0xFF6E93BF);
        apLabel.setTextSize(10 * dp);
        apLabel.setTypeface(monoBold);
        apLabel.setColor(0xFF8FC3FF);
        apSel.setStyle(Paint.Style.STROKE);
        apSel.setStrokeWidth(2f * dp);
        apSel.setColor(0xFF8FC3FF);

        buildPlanePaths();

        taps = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                Aircraft hit = hitTest(e.getX(), e.getY());
                Airports.Airport ap = hit == null ? hitAirport(e.getX(), e.getY()) : null;
                if (listener == null) return true;
                if (ap != null) listener.onAirportTapped(ap);
                else listener.onAircraftTapped(hit);
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                stepRange(-1);
                return true;
            }
        });
        pinch = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                setRange(rangeNm / d.getScaleFactor());
                return true;
            }
        });
    }

    private void buildPlanePaths() {
        // Airliner silhouette in a unit box, nose up (-y).
        float[][] pts = {{0, -1}, {.12f, -.78f}, {.12f, -.25f}, {1, .18f}, {1, .34f}, {.12f, .12f},
                {.09f, .64f}, {.38f, .84f}, {.38f, .96f}, {0, .87f}};
        planePath.moveTo(pts[0][0], pts[0][1]);
        for (int i = 1; i < pts.length; i++) planePath.lineTo(pts[i][0], pts[i][1]);
        for (int i = pts.length - 2; i >= 1; i--) planePath.lineTo(-pts[i][0], pts[i][1]);
        planePath.close();
        // Helicopter: body + rotor cross.
        heliPath.addCircle(0, -.1f, .42f, Path.Direction.CW);
        heliPath.addRect(-.08f, .2f, .08f, 1f, Path.Direction.CW);
        heliPath.addRect(-1f, -.16f, 1f, -.04f, Path.Direction.CW);
        heliPath.addRect(-.06f, -1.05f, .06f, .85f, Path.Direction.CW);
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setAircraft(Collection<Aircraft> list) {
        aircraft.clear();
        aircraft.addAll(list);
        // Draw high planes last so they sit on top.
        aircraft.sort((a, b) -> Integer.compare(a.altFt, b.altFt));
    }

    void setSelected(Aircraft a) {
        selected = a;
    }

    void setAirports(List<Airports.Airport> list) {
        airports.clear();
        airports.addAll(list);
    }

    void setSelectedAirport(Airports.Airport ap) {
        selectedAirport = ap;
    }

    void setCenter(double lat, double lon, double headingDeg) {
        centerLat = lat;
        centerLon = lon;
        if (!Double.isNaN(headingDeg)) heading = headingDeg;
    }

    void setStatus(String s, boolean isStale) {
        status = s == null ? "" : s;
        stale = isStale;
    }

    private String speedLine = "";

    void setSpeedLine(String s) {
        speedLine = s == null ? "" : s;
    }

    boolean toggleHeadingUp() {
        headingUp = !headingUp;
        return headingUp;
    }

    double getRangeNm() {
        return rangeNm;
    }

    void setRange(double nm) {
        double r = Math.max(RANGES[0], Math.min(RANGES[RANGES.length - 1], nm));
        if (Math.abs(r - rangeNm) < 1e-6) return;
        rangeNm = r;
        if (listener != null) listener.onRangeChanged(rangeNm);
    }

    /** dir = -1 zooms in, +1 zooms out, snapping to the preset ranges. */
    void stepRange(int dir) {
        if (dir < 0) {
            for (int i = RANGES.length - 1; i >= 0; i--) {
                if (RANGES[i] < rangeNm - 1e-6) {
                    setRange(RANGES[i]);
                    return;
                }
            }
        } else {
            for (double r : RANGES) {
                if (r > rangeNm + 1e-6) {
                    setRange(r);
                    return;
                }
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        pinch.onTouchEvent(e);
        if (!pinch.isInProgress()) taps.onTouchEvent(e);
        return true;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        cx = w / 2f;
        cy = h / 2f;
        radius = Math.min(w, h) / 2f - 22 * dp;
        sweepShader = new SweepGradient(0, 0,
                new int[]{0x0000FF99, 0x0000FF99, 0x1A30FF9A, 0x6630FF9A},
                new float[]{0f, 0.80f, 0.94f, 1f});
        sweepFill.setShader(sweepShader);
        bg.setShader(new RadialGradient(cx, cy, Math.max(w, h) * 0.75f,
                new int[]{0xFF0A1F19, 0xFF061210, 0xFF030706},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
    }

    private double rotation() {
        return headingUp ? heading : 0;
    }

    /** Screen position for a lat/lon, or null when there's no own position yet. */
    private boolean project(double lat, double lon, float[] out) {
        if (Double.isNaN(centerLat)) return false;
        double d = Geo.distanceNm(centerLat, centerLon, lat, lon);
        double b = Math.toRadians(Geo.bearing(centerLat, centerLon, lat, lon) - rotation());
        float r = (float) (d / rangeNm * radius);
        out[0] = cx + (float) (r * Math.sin(b));
        out[1] = cy - (float) (r * Math.cos(b));
        return true;
    }

    private Aircraft hitTest(float x, float y) {
        long now = SystemClock.elapsedRealtime();
        float[] p = new float[2];
        Aircraft best = null;
        float bestD = 34 * dp;
        for (Aircraft a : aircraft) {
            double[] ll = a.predict(now);
            if (!project(ll[0], ll[1], p)) continue;
            float d = (float) Math.hypot(p[0] - x, p[1] - y);
            if (d < bestD) {
                bestD = d;
                best = a;
            }
        }
        return best;
    }

    static int altitudeColor(Aircraft a) {
        if (a.isEmergency()) return 0xFFFF3B3B;
        if (a.onGround) return 0xFF9AA3AD;
        if (a.altFt == Aircraft.NO_ALT) return 0xFFCCCCCC;
        // Orange near the ground, through yellow/green/cyan, to violet at cruise.
        float t = Math.max(0, Math.min(1, a.altFt / 40000f));
        float hue = 28 + 252 * (float) Math.pow(t, 0.8);
        return Color.HSVToColor(new float[]{hue, 0.78f, 1f});
    }

    @Override
    protected void onDraw(Canvas c) {
        long now = SystemClock.elapsedRealtime();
        float w = getWidth(), h = getHeight();
        c.drawRect(0, 0, w, h, bg);

        float sweepBearing = (now % (long) (360_000 / SWEEP_DEG_PER_SEC)) * SWEEP_DEG_PER_SEC / 1000f;
        double rot = rotation();

        drawScope(c, rot);

        // Sweep wedge (screen angle 0 = east; compass bearing b is at screen angle b - 90).
        c.save();
        c.translate(cx, cy);
        c.rotate(sweepBearing - 90);
        c.drawCircle(0, 0, radius, sweepFill);
        c.drawLine(0, 0, radius, 0, sweepLine);
        c.restore();

        // Own position.
        float pulse = (now % 2000) / 2000f;
        me.setColor(Color.argb((int) (120 * (1 - pulse)), 124, 255, 196));
        c.drawCircle(cx, cy, 6 * dp + 16 * dp * pulse, me);
        me.setColor(0xFF7CFFC4);
        c.save();
        c.translate(cx, cy);
        if (headingUp) {
            c.scale(7 * dp, 7 * dp);
            tmpPath.reset();
            tmpPath.moveTo(0, -1);
            tmpPath.lineTo(.75f, .8f);
            tmpPath.lineTo(0, .4f);
            tmpPath.lineTo(-.75f, .8f);
            tmpPath.close();
            c.drawPath(tmpPath, me);
        } else {
            c.drawCircle(0, 0, 4.5f * dp, me);
        }
        c.restore();

        if (Double.isNaN(centerLat)) {
            drawHud(c, now);
            postInvalidateOnAnimation();
            return;
        }

        float[] p = new float[2];
        float[] q = new float[2];
        drawAirports(c, now, p, q);
        // Trails first, then planes.
        for (Aircraft a : aircraft) {
            int col = altitudeColor(a);
            int n = a.trail.size(), i = 0;
            for (double[] t : a.trail) {
                i++;
                if (!project(t[0], t[1], p)) continue;
                if (outside(p)) continue;
                float f = i / (float) (n + 1);
                trail.setColor((col & 0x00FFFFFF) | ((int) (160 * f) << 24));
                c.drawCircle(p[0], p[1], (1f + 1.2f * f) * dp, trail);
            }
        }

        for (Aircraft a : aircraft) {
            double[] ll = a.predict(now);
            if (!project(ll[0], ll[1], p) || outside(p)) continue;
            int col = altitudeColor(a);
            boolean isSel = a == selected;

            // Afterglow: brightest just after the sweep passes over.
            double b = Geo.bearing(centerLat, centerLon, ll[0], ll[1]);
            float since = (float) (((sweepBearing - b) % 360 + 360) % 360) / 360f;
            float glow = (float) Math.pow(1 - since, 4);
            if (a.isEmergency()) glow = Math.max(glow, (now / 400) % 2 == 0 ? 1f : 0.2f);
            halo.setColor((col & 0x00FFFFFF) | ((int) (40 + 170 * glow) << 24));
            c.drawCircle(p[0], p[1], (isSel ? 16 : 11) * dp, halo);

            // One-minute track vector.
            if (!Double.isNaN(a.gsKt) && !Double.isNaN(a.trackDeg) && !a.onGround) {
                double[] ahead = Geo.offset(ll[0], ll[1], a.trackDeg, a.gsKt / 60.0);
                if (project(ahead[0], ahead[1], q)) {
                    vector.setColor((col & 0x00FFFFFF) | 0x99000000);
                    c.drawLine(p[0], p[1], q[0], q[1], vector);
                }
            }

            // The plane itself.
            float size = (isSel ? 13 : 10) * dp;
            if (a.altFt != Aircraft.NO_ALT && a.altFt > 25000) size *= 1.1f;
            c.save();
            c.translate(p[0], p[1]);
            float track = Double.isNaN(a.trackDeg) ? 0 : (float) (a.trackDeg - rot);
            c.rotate(track);
            c.scale(size, size);
            plane.setColor(col);
            Path shape = a.isHelicopter() ? heliPath : planePath;
            c.drawPath(shape, plane);
            planeEdge.setStrokeWidth(1f * dp / size);
            c.drawPath(shape, planeEdge);
            c.restore();

            if (isSel) {
                float rr = 20 * dp + 3 * dp * (float) Math.sin(now / 180.0);
                c.drawCircle(p[0], p[1], rr, selRing);
                c.drawLine(cx, cy, p[0], p[1], selLine);
            }

            // Label.
            String l1 = a.label();
            String l2 = a.altitudeText() + (a.vrateFpm > 300 ? " ▲" : a.vrateFpm < -300 ? " ▼" : "");
            float lx = p[0] + 13 * dp, ly = p[1] - 4 * dp;
            label.setColor(isSel ? Color.WHITE : 0xEEFFFFFF);
            c.drawText(l1, lx, ly, labelShadow);
            c.drawText(l1, lx, ly, label);
            subLabel.setColor(col);
            labelShadow.setTextSize(subLabel.getTextSize());
            c.drawText(l2, lx, ly + 12 * dp, labelShadow);
            c.drawText(l2, lx, ly + 12 * dp, subLabel);
            labelShadow.setTextSize(label.getTextSize());
        }

        drawHud(c, now);
        postInvalidateOnAnimation();
    }

    private void drawAirports(Canvas c, long now, float[] p, float[] q) {
        boolean runwaysVisible = rangeNm <= 30;
        float pxPerFt = (float) (radius / (rangeNm * 6076.12));
        for (Airports.Airport ap : airports) {
            if (!project(ap.lat, ap.lon, p) || outside(p)) continue;
            boolean drewRunways = false;
            if (runwaysVisible && ap.kind != 'S' || rangeNm <= 10) {
                for (Airports.Runway r : ap.runways) {
                    if (!r.hasEnds()) continue;
                    if (!project(r.leLat, r.leLon, p) || !project(r.heLat, r.heLon, q)) continue;
                    apRunway.setStrokeWidth(Math.max(2.5f * dp, r.widthFt * pxPerFt * 2.5f));
                    c.drawLine(p[0], p[1], q[0], q[1], apRunway);
                    drewRunways = true;
                }
                project(ap.lat, ap.lon, p);
            }
            float rr = ap.kind == 'L' ? 7 * dp : ap.kind == 'M' ? 5.5f * dp : 3.5f * dp;
            if (!drewRunways) {
                c.drawCircle(p[0], p[1], rr, apRing);
                if (ap.kind == 'L' || ap.kind == 'M') {
                    for (int i = 0; i < 4; i++) {
                        double a = Math.toRadians(i * 90 + 45);
                        float x1 = p[0] + (float) (rr * Math.cos(a)), y1 = p[1] + (float) (rr * Math.sin(a));
                        float x2 = p[0] + (float) ((rr + 3 * dp) * Math.cos(a)), y2 = p[1] + (float) ((rr + 3 * dp) * Math.sin(a));
                        c.drawLine(x1, y1, x2, y2, apRing);
                    }
                }
            }
            boolean showLabel = ap.kind == 'L' || (ap.kind == 'M' && rangeNm <= 80) || rangeNm <= 15
                    || ap == selectedAirport;
            if (showLabel) {
                String t = ap.shortCode();
                float tw = apLabel.measureText(t);
                c.drawText(t, p[0] - tw / 2, p[1] + rr + 13 * dp, labelShadowFor(apLabel));
                c.drawText(t, p[0] - tw / 2, p[1] + rr + 13 * dp, apLabel);
            }
            if (ap == selectedAirport) {
                float s = 16 * dp + 3 * dp * (float) Math.sin(now / 180.0);
                c.drawCircle(p[0], p[1], s, apSel);
                c.drawLine(cx, cy, p[0], p[1], selLine);
            }
        }
    }

    private final Paint apShadow = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Paint labelShadowFor(Paint src) {
        apShadow.set(src);
        apShadow.setColor(0xDD000000);
        apShadow.setStyle(Paint.Style.STROKE);
        apShadow.setStrokeWidth(3 * dp);
        return apShadow;
    }

    private Airports.Airport hitAirport(float x, float y) {
        float[] p = new float[2];
        Airports.Airport best = null;
        float bestD = 28 * dp;
        for (Airports.Airport ap : airports) {
            if (!project(ap.lat, ap.lon, p)) continue;
            float d = (float) Math.hypot(p[0] - x, p[1] - y);
            // Prefer bigger airports when two are close together.
            if (ap.kind == 'L') d -= 4 * dp;
            if (d < bestD) {
                bestD = d;
                best = ap;
            }
        }
        return best;
    }

    private boolean outside(float[] p) {
        return Math.hypot(p[0] - cx, p[1] - cy) > radius + 4 * dp;
    }

    private void drawScope(Canvas c, double rot) {
        // Rings and labels.
        for (int i = 1; i <= 4; i++) {
            float r = radius * i / 4f;
            c.drawCircle(cx, cy, r, i == 4 ? ring : ringFaint);
            String t = fmtRange(rangeNm * i / 4.0);
            c.drawText(t, cx + 4 * dp, cy - r - 3 * dp, ringText);
        }
        c.drawLine(cx - radius, cy, cx + radius, cy, ringFaint);
        c.drawLine(cx, cy - radius, cx, cy + radius, ringFaint);

        // Compass ticks around the outer ring.
        c.save();
        c.translate(cx, cy);
        c.rotate((float) -rot);
        for (int d = 0; d < 360; d += 5) {
            float len = d % 30 == 0 ? 10 * dp : d % 10 == 0 ? 6 * dp : 3 * dp;
            c.drawLine(0, -radius, 0, -radius + len, tick);
            c.rotate(5);
        }
        c.restore();
        String[] names = {"N", "E", "S", "W"};
        for (int i = 0; i < 4; i++) {
            double a = Math.toRadians(i * 90 - rot);
            float r = radius + 12 * dp;
            float x = cx + (float) (r * Math.sin(a));
            float y = cy - (float) (r * Math.cos(a)) + 5 * dp;
            cardinal.setColor(i == 0 ? 0xFFFF6B6B : 0xFF7CFFC4);
            c.drawText(names[i], x, y, cardinal);
        }
    }

    private void drawHud(Canvas c, long now) {
        float x = 14 * dp, y = 22 * dp;
        c.drawText("RANGE " + fmtRange(rangeNm), x, y, hud);
        c.drawText(aircraft.size() + " AIRCRAFT", x, y + 17 * dp, hud);
        hudSmall.setColor(headingUp ? 0xFFFFD166 : 0xFF3FAF85);
        c.drawText(headingUp ? "TRACK UP" : "NORTH UP", x, y + 32 * dp, hudSmall);
        hudSmall.setColor(stale ? 0xFFFF8A65 : 0xFF3FAF85);
        float right = getWidth() - 14 * dp;
        String s = status;
        float sw = hudSmall.measureText(s);
        c.drawText(s, right - sw, y, hudSmall);
        String clock = String.format(Locale.US, "%tH:%<tM:%<tS", System.currentTimeMillis());
        float cw = hud.measureText(clock);
        c.drawText(clock, right - cw, y + 17 * dp, hud);
        if (!speedLine.isEmpty()) {
            hudSmall.setColor(0xFF3FAF85);
            c.drawText(speedLine, right - hudSmall.measureText(speedLine), y + 32 * dp, hudSmall);
        }
    }

    private static String fmtRange(double nm) {
        if (nm < 10 && Math.abs(nm - Math.round(nm)) > 0.05) return String.format(Locale.US, "%.1f NM", nm);
        return String.format(Locale.US, "%d NM", Math.round(nm));
    }
}

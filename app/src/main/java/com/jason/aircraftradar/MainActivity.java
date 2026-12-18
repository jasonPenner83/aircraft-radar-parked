package com.jason.aircraftradar;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

/**
 * Aircraft Radar. One activity that works the same on the phone and on the car screen (Android
 * Auto parked app). Polls the ADS-B feed every 5 s around the phone's GPS position.
 */
public class MainActivity extends Activity implements RadarView.Listener, LocationListener {
    private static final long POLL_MS = 5_000;
    private static final long DROP_AFTER_MS = 60_000;
    private static final double MOVING_KMH = 15;   // cover the radar above this (truck speed)
    private static final double STOPPED_KMH = 8;   // and lift the cover below this
    private static final int LOCATION_REQUEST = 1;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final ExecutorService lookups = Executors.newSingleThreadExecutor();
    private final Map<String, Aircraft> aircraft = new HashMap<>();
    private final Map<String, Net.Info> infoCache = new HashMap<>();

    private float dp;
    private LinearLayout content;
    private RadarView radar;
    private DetailsPanel panel;
    private AirportPanel airportPanel;
    private Airports airportDb;
    private Airports.Airport selectedAirport;
    private double apLat = Double.NaN, apLon = Double.NaN, apRange;
    private final Map<String, Net.Metar> metarCache = new HashMap<>();
    private final Map<String, Long> metarAt = new HashMap<>();
    private TextView cover, toast, barsBtn, upBtn;
    private Aircraft selected;

    private LocationManager lm;
    private double myLat = Double.NaN, myLon = Double.NaN;
    private double myHeading = Double.NaN;
    private double speedKmh = Double.NaN;
    private String speedDetail = "";
    private boolean speedBusy;
    private final ExecutorService speedExec = Executors.newSingleThreadExecutor();
    private int movingFixes = 0;
    private boolean driving;

    private boolean polling, resumed;
    private int lastRadius;
    private double lastPollLat = Double.NaN, lastPollLon = Double.NaN;
    private long lastOk, lastPoll;
    private String source = "", error = "";
    private boolean barsHidden;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        content = new LinearLayout(this);
        radar = new RadarView(this);
        radar.setListener(this);
        panel = new DetailsPanel(this, () -> select(null));
        panel.setVisibility(View.GONE);
        airportPanel = new AirportPanel(this, new AirportPanel.Actions() {
            @Override
            public void onClose() {
                selectAirport(null);
            }

            @Override
            public void onListen(Airports.Airport ap) {
                listenToAtc(ap);
            }
        });
        airportPanel.setVisibility(View.GONE);
        content.addView(radar);
        content.addView(panel);
        content.addView(airportPanel);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));

        // Controls, bottom left.
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.addView(button("+", v -> radar.stepRange(-1)));
        controls.addView(button("−", v -> radar.stepRange(1)));
        upBtn = button("N", v -> upBtn.setText(radar.toggleHeadingUp() ? "T" : "N"));
        controls.addView(upBtn);
        barsBtn = button("⛶", v -> {
            barsHidden = !barsHidden;
            applyBars();
        });
        controls.addView(barsBtn);
        controls.addView(button("⟳", v -> checkForUpdate()));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        clp.setMargins((int) (10 * dp), 0, 0, (int) (10 * dp));
        root.addView(controls, clp);

        // Little message strip, bottom centre.
        toast = new TextView(this);
        toast.setTextColor(Color.WHITE);
        toast.setTextSize(13);
        toast.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        toast.setPadding((int) (14 * dp), (int) (8 * dp), (int) (14 * dp), (int) (8 * dp));
        GradientDrawable tb = new GradientDrawable();
        tb.setColor(0xE60B1A16);
        tb.setCornerRadius(18 * dp);
        tb.setStroke((int) dp, 0xFF2D8F6A);
        toast.setBackground(tb);
        toast.setVisibility(View.GONE);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        tlp.bottomMargin = (int) (14 * dp);
        root.addView(toast, tlp);

        // Driving cover.
        cover = new TextView(this);
        cover.setBackgroundColor(0xF2000000);
        cover.setTextColor(0xFF7CFFC4);
        cover.setTextSize(22);
        cover.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        cover.setGravity(Gravity.CENTER);
        cover.setPadding((int) (24 * dp), 0, (int) (24 * dp), 0);
        cover.setClickable(true);
        cover.setVisibility(View.GONE);
        root.addView(cover, new FrameLayout.LayoutParams(-1, -1));

        // Keep everything clear of the status/nav bars and camera cutout when they're showing.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsets.CONSUMED;
        });
        setContentView(root);
        barsHidden = onCarScreen();
        layoutForShape();

        lm = getSystemService(LocationManager.class);
        if (!hasLocationPermission()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION_REQUEST);
        }
        radar.setStatus("WAITING FOR GPS", true);

        lookups.execute(() -> {
            try {
                Airports db = Airports.load(getApplicationContext());
                main.post(() -> {
                    airportDb = db;
                    refreshAirports(true);
                });
            } catch (Exception e) {
                main.post(() -> showToast("Couldn't load airports: " + e.getMessage()));
            }
        });
    }

    /** Recomputes the airports worth drawing when we've moved or zoomed. */
    private void refreshAirports(boolean force) {
        if (airportDb == null || Double.isNaN(myLat)) return;
        double range = radar.getRangeNm();
        if (!force && !Double.isNaN(apLat) && range == apRange
                && Geo.distanceNm(apLat, apLon, myLat, myLon) < Math.max(0.5, range / 20)) return;
        apLat = myLat;
        apLon = myLon;
        apRange = range;
        java.util.List<Airports.Airport> list = airportDb.near(myLat, myLon, range * 1.5, range);
        if (selectedAirport != null && !list.contains(selectedAirport)) list.add(selectedAirport);
        radar.setAirports(list);
    }

    private TextView button(String label, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextSize(22);
        b.setTextColor(0xFF7CFFC4);
        b.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        b.setGravity(Gravity.CENTER);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(0xCC0B1A16);
        d.setStroke((int) (1.5f * dp), 0xFF2D8F6A);
        b.setBackground(d);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) (52 * dp), (int) (52 * dp));
        lp.topMargin = (int) (8 * dp);
        b.setLayoutParams(lp);
        return b;
    }

    private boolean onCarScreen() {
        Display d = getDisplay();
        return d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY;
    }

    /** Side panel in landscape (car screen), bottom sheet in portrait (phone). */
    private void layoutForShape() {
        int w = getResources().getDisplayMetrics().widthPixels;
        int h = getResources().getDisplayMetrics().heightPixels;
        boolean landscape = w >= h;
        content.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rlp = landscape
                ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(-1, 0, 1);
        radar.setLayoutParams(rlp);
        LinearLayout.LayoutParams plp;
        if (landscape) {
            int pw = (int) Math.min(360 * dp, w * 0.46f);
            plp = new LinearLayout.LayoutParams(pw, -1);
            panel.setPhotoHeight((int) ((pw - 28 * dp) * 0.5f));
        } else {
            plp = new LinearLayout.LayoutParams(-1, (int) (h * 0.48f));
            panel.setPhotoHeight((int) (140 * dp));
        }
        panel.setLayoutParams(plp);
        airportPanel.setLayoutParams(new LinearLayout.LayoutParams(plp.width, plp.height));
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        dp = getResources().getDisplayMetrics().density;
        layoutForShape();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        applyBars();
        startLocation();
        main.post(tick);
        main.post(speedTick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        main.removeCallbacks(tick);
        main.removeCallbacks(speedTick);
        if (lm != null) lm.removeUpdates(this);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        net.shutdownNow();
        lookups.shutdownNow();
        speedExec.shutdownNow();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyBars();
    }

    private void applyBars() {
        WindowInsetsController c = getWindow().getInsetsController();
        if (c != null) {
            if (barsHidden) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            } else {
                c.show(WindowInsets.Type.systemBars());
            }
        }
        if (barsBtn != null) barsBtn.setTextColor(barsHidden ? 0xFFFFD166 : 0xFF7CFFC4);
    }

    // ---- Location ----------------------------------------------------------------------------

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == LOCATION_REQUEST) {
            if (hasLocationPermission()) startLocation();
            else showToast("Location is needed to find aircraft around you");
        }
    }

    @SuppressWarnings("MissingPermission")
    private void startLocation() {
        if (lm == null || !hasLocationPermission()) return;
        lm.removeUpdates(this);
        Location best = null;
        for (String p : lm.getProviders(true)) {
            try {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            } catch (SecurityException ignored) {
            }
            try {
                lm.requestLocationUpdates(p, 1000, 0, this, Looper.getMainLooper());
            } catch (Exception ignored) {
            }
        }
        if (best != null && Double.isNaN(myLat)) onLocationChanged(best);
    }

    @Override
    public void onLocationChanged(Location l) {
        // Prefer GPS fixes; ignore a coarse network fix right after a good GPS one.
        if (!LocationManager.GPS_PROVIDER.equals(l.getProvider()) && !Double.isNaN(myLat)
                && l.hasAccuracy() && l.getAccuracy() > 100 && SystemClock.elapsedRealtime() - lastGps < 10_000) {
            return;
        }
        if (LocationManager.GPS_PROVIDER.equals(l.getProvider())) lastGps = SystemClock.elapsedRealtime();
        myLat = l.getLatitude();
        myLon = l.getLongitude();
        // Phone GPS only places the radar (and turns it for track-up); it never decides "driving".
        if (l.hasSpeed() && l.getSpeed() > 1.5f && l.hasBearing()) myHeading = l.getBearing();
        radar.setCenter(myLat, myLon, myHeading);
        refreshAirports(false);
        if (Double.isNaN(lastPollLat)) pollNow();
    }

    private long lastGps;

    @Override
    public void onProviderDisabled(String provider) {
    }

    @Override
    public void onProviderEnabled(String provider) {
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {
    }

    /**
     * Driving cover, same rule as Nuvio Auto: only the truck's own speed counts (from aa-proxy on
     * the Pi). No speed reading at all means "parked", so the radar stays up.
     */
    private final Runnable speedTick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            if (!speedBusy) {
                speedBusy = true;
                speedExec.execute(() -> {
                    TruckSpeed.Reading r = TruckSpeed.read(getApplicationContext());
                    main.post(() -> {
                        speedBusy = false;
                        onTruckSpeed(r);
                    });
                });
            }
            main.postDelayed(this, 1000);
        }
    };

    private void onTruckSpeed(TruckSpeed.Reading r) {
        speedKmh = r.kmh;
        speedDetail = r.detail;
        radar.setSpeedLine(Double.isNaN(r.kmh)
                ? "NO TRUCK SPEED · PARKED"
                : String.format(Locale.US, "TRUCK %d KM/H", Math.round(r.kmh)));
        if (Double.isNaN(r.kmh)) movingFixes = 0;           // no speed = parked
        else if (r.kmh > MOVING_KMH) movingFixes++;
        else if (r.kmh < STOPPED_KMH) movingFixes = 0;
        boolean nowDriving = movingFixes >= 3;
        if (nowDriving != driving) {
            driving = nowDriving;
            cover.setVisibility(driving ? View.VISIBLE : View.GONE);
            if (driving) {
                select(null);
                selectAirport(null);
            } else {
                pollNow();
            }
        }
        if (driving) {
            cover.setText(String.format(Locale.US,
                    "✈  RADAR PAUSED\n\nThe truck is moving (%d km/h).\nIt comes back when you stop.",
                    Math.round(r.kmh)));
        }
    }

    // ---- Polling -----------------------------------------------------------------------------

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastPoll >= POLL_MS) pollNow();
            updateStatus(now);
            if (selected != null && panel.getVisibility() == View.VISIBLE) {
                panel.showLive(selected, myLat, myLon, now);
            }
            if (selectedAirport != null) {
                airportPanel.showLive(myLat, myLon, trafficNear(selectedAirport, now));
            }
            main.postDelayed(this, 1000);
        }
    };

    private int wantedRadius() {
        // Cover the corners of the scope too, plus a margin for planes flying in.
        return (int) Math.ceil(Math.min(250, Math.max(10, radar.getRangeNm() * 1.5)));
    }

    private void pollNow() {
        if (polling || Double.isNaN(myLat) || driving) return;
        polling = true;
        lastPoll = SystemClock.elapsedRealtime();
        final double lat = myLat, lon = myLon;
        final int radius = wantedRadius();
        net.execute(() -> {
            try {
                Net.Feed feed = Net.fetchNearby(lat, lon, radius);
                main.post(() -> onFeed(feed, lat, lon, radius));
            } catch (Exception e) {
                main.post(() -> {
                    polling = false;
                    error = e.getMessage() == null ? "network error" : e.getMessage();
                });
            }
        });
    }

    private void onFeed(Net.Feed feed, double lat, double lon, int radius) {
        polling = false;
        long now = SystemClock.elapsedRealtime();
        lastOk = now;
        error = "";
        source = feed.source;
        lastRadius = radius;
        lastPollLat = lat;
        lastPollLon = lon;
        JSONArray ac = feed.aircraft;
        for (int i = 0; i < ac.length(); i++) {
            JSONObject o = ac.optJSONObject(i);
            if (o == null) continue;
            String hex = o.optString("hex", "").toLowerCase(Locale.US).replace("~", "");
            if (hex.isEmpty()) continue;
            Aircraft a = aircraft.get(hex);
            if (a == null) a = new Aircraft(hex);
            if (a.update(o, now)) aircraft.put(hex, a);
        }
        for (Iterator<Aircraft> it = aircraft.values().iterator(); it.hasNext(); ) {
            Aircraft a = it.next();
            if (now - a.updatedAt > DROP_AFTER_MS && a != selected) it.remove();
        }
        radar.setAircraft(aircraft.values());
        if (selected != null) {
            if (!panel.isShowing(selected)) loadInfo(selected); // callsign changed
            panel.showLive(selected, myLat, myLon, now);
        }
    }

    private void updateStatus(long now) {
        if (Double.isNaN(myLat)) {
            radar.setStatus(hasLocationPermission() ? "WAITING FOR GPS" : "NO LOCATION PERMISSION", true);
            return;
        }
        if (lastOk == 0) {
            radar.setStatus(error.isEmpty() ? "CONNECTING…" : "OFFLINE · " + shorten(error), true);
            return;
        }
        long age = (now - lastOk) / 1000;
        boolean stale = age > 20;
        String s = (stale ? "STALE " : "LIVE ") + age + "s · " + source.toUpperCase(Locale.US);
        if (!error.isEmpty() && stale) s += " · " + shorten(error);
        radar.setStatus(s, stale);
    }

    private static String shorten(String s) {
        return s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }

    // ---- Selection ---------------------------------------------------------------------------

    @Override
    public void onAircraftTapped(Aircraft a) {
        if (a == null) selectAirport(null);
        select(a);
    }

    @Override
    public void onAirportTapped(Airports.Airport ap) {
        selectAirport(ap);
    }

    private void selectAirport(Airports.Airport ap) {
        selectedAirport = ap;
        radar.setSelectedAirport(ap);
        if (ap == null) {
            airportPanel.setVisibility(View.GONE);
            return;
        }
        if (selected != null) select(null);
        airportPanel.show(ap, airportDb.freqs(ap.ident));
        airportPanel.setVisibility(View.VISIBLE);
        airportPanel.showLive(myLat, myLon, trafficNear(ap, SystemClock.elapsedRealtime()));
        Long at = metarAt.get(ap.ident);
        if (at != null && SystemClock.elapsedRealtime() - at < 10 * 60_000) {
            airportPanel.setMetar(ap, metarCache.get(ap.ident));
            return;
        }
        lookups.execute(() -> {
            Net.Metar m = Net.metar(ap.ident);
            main.post(() -> {
                metarCache.put(ap.ident, m);
                metarAt.put(ap.ident, SystemClock.elapsedRealtime());
                airportPanel.setMetar(ap, m);
            });
        });
    }

    /** Aircraft within 10 nm of the airport and below 6,000 ft above it: likely arriving/departing. */
    private String trafficNear(Airports.Airport ap, long now) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Aircraft a : aircraft.values()) {
            double[] ll = a.predict(now);
            double d = Geo.distanceNm(ap.lat, ap.lon, ll[0], ll[1]);
            if (d > 10) continue;
            if (!a.onGround && a.altFt != Aircraft.NO_ALT && a.altFt - ap.elevFt > 6000) continue;
            n++;
            if (n <= 8) {
                String what = a.onGround ? "on ground" : a.vrateFpm < -300 ? "descending" : a.vrateFpm > 300 ? "climbing" : "";
                sb.append(String.format(Locale.US, "%-8s %4.1f nm  %s %s\n", a.label(), d, a.altitudeText(), what));
            }
        }
        if (n == 0) return "Nothing within 10 nm below 6,000 ft";
        String head = n + (n == 1 ? " aircraft" : " aircraft") + " within 10 nm, low:\n";
        return head + sb.toString().trim() + (n > 8 ? "\n…" : "");
    }

    /**
     * LiveATC's terms don't allow playing their streams inside other apps without permission,
     * so this opens LiveATC's own page for the airport on the phone. Audio plays through the
     * truck like any phone audio.
     */
    private void listenToAtc(Airports.Airport ap) {
        android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("https://www.liveatc.net/search/?icao=" + ap.ident));
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        android.app.ActivityOptions opts = android.app.ActivityOptions.makeBasic();
        if (onCarScreen()) opts.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
        try {
            startActivity(i, opts.toBundle());
            showToast(onCarScreen() ? "LiveATC opened on the phone" : "Opening LiveATC…");
        } catch (Exception e) {
            try {
                startActivity(i);
            } catch (Exception e2) {
                showToast("No browser to open LiveATC");
            }
        }
    }

    @Override
    public void onRangeChanged(double rangeNm) {
        refreshAirports(true);
        if (wantedRadius() > lastRadius) main.postDelayed(this::pollNow, 300);
        showToast(String.format(Locale.US, "Range %s nm", rangeNm < 10 ? String.valueOf(rangeNm) : String.valueOf(Math.round(rangeNm))));
    }

    private void select(Aircraft a) {
        selected = a;
        radar.setSelected(a);
        if (a == null) {
            panel.setVisibility(View.GONE);
            return;
        }
        if (selectedAirport != null) selectAirport(null);
        panel.setVisibility(View.VISIBLE);
        loadInfo(a);
        panel.showLive(a, myLat, myLon, SystemClock.elapsedRealtime());
    }

    private void loadInfo(Aircraft a) {
        panel.showLoading(a);
        final String key = DetailsPanel.key(a);
        Net.Info cached = infoCache.get(key);
        if (cached != null) {
            panel.showInfo(a, cached);
            return;
        }
        final String hex = a.hex, cs = a.callsign;
        lookups.execute(() -> {
            Net.Info info = Net.lookup(hex, cs);
            main.post(() -> {
                infoCache.put(key, info);
                if (selected != null && DetailsPanel.key(selected).equals(key)) panel.showInfo(selected, info);
            });
        });
    }

    // ---- Messages ----------------------------------------------------------------------------

    private void showToast(String msg) {
        toast.setText(msg);
        toast.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideToast);
        main.postDelayed(hideToast, 2500);
    }

    private final Runnable hideToast = () -> toast.setVisibility(View.GONE);

    // ---- Updates -----------------------------------------------------------------------------

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
    }

    private void checkForUpdate() {
        showToast("Checking for updates…");
        final int installed = Updater.installedVersion(this);
        net.execute(() -> {
            try {
                Updater.Release r = Updater.latest();
                main.post(() -> {
                    if (r.versionCode > 0 && r.versionCode <= installed) {
                        dialog().setTitle("Aircraft Radar 1." + installed)
                                .setMessage("You have the latest build.")
                                .setPositiveButton("OK", null)
                                .setNeutralButton("Reinstall", (d, w) -> startInstall(r))
                                .show();
                    } else {
                        dialog().setTitle("Update available")
                                .setMessage("Build 1." + (r.versionCode > 0 ? r.versionCode : "?")
                                        + " is ready (you have 1." + installed + ").\n\nIt installs through Shizuku "
                                        + "with a Play Store installer record, so Android Auto keeps listing it.")
                                .setPositiveButton("Install", (d, w) -> startInstall(r))
                                .setNegativeButton("Later", null)
                                .show();
                    }
                });
            } catch (Exception e) {
                main.post(() -> showToast("Update check failed: " + shorten(String.valueOf(e.getMessage()))));
            }
        });
    }

    private void startInstall(Updater.Release r) {
        switch (Updater.shizukuState()) {
            case NOT_RUNNING:
                dialog().setTitle("Shizuku isn't running")
                        .setMessage("Start Shizuku on the phone, then tap ⟳ again. (Or install the APK "
                                + "from GitHub with KingInstaller + Shizuku like before.)")
                        .setPositiveButton("OK", null).show();
                return;
            case NEEDS_PERMISSION:
                Shizuku.addRequestPermissionResultListener(new Shizuku.OnRequestPermissionResultListener() {
                    @Override
                    public void onRequestPermissionResult(int requestCode, int grantResult) {
                        if (requestCode != Updater.SHIZUKU_REQUEST) return;
                        Shizuku.removeRequestPermissionResultListener(this);
                        main.post(() -> {
                            if (grantResult == PackageManager.PERMISSION_GRANTED) startInstall(r);
                            else showToast("Shizuku permission denied");
                        });
                    }
                });
                try {
                    Shizuku.requestPermission(Updater.SHIZUKU_REQUEST);
                } catch (Throwable t) {
                    showToast("Couldn't ask Shizuku: " + t.getMessage());
                }
                return;
            case READY:
            default:
                break;
        }
        showToast("Downloading update…");
        net.execute(() -> {
            try {
                Updater.downloadAndInstall(this, r, pct -> {
                    if (pct % 10 == 0) main.post(() -> showToast("Downloading " + pct + "%"));
                });
                main.post(() -> showToast("Installed. Reopen Aircraft Radar."));
            } catch (Exception e) {
                main.post(() -> dialog().setTitle("Update failed")
                        .setMessage(String.valueOf(e.getMessage()))
                        .setPositiveButton("OK", null).show());
            }
        });
    }
}

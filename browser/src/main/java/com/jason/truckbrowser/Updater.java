package com.jason.truckbrowser;

import android.content.Context;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

import rikka.shizuku.Shizuku;

/**
 * Updates the app in place from the repo's "browser-latest" release. The APK is installed through
 * Shizuku with `pm install -r -i com.android.vending`, so it keeps the Play Store installer record
 * Android Auto needs (the same thing KingInstaller does), without uninstalling first.
 */
final class Updater {
    static final String RELEASE_API =
            "https://api.github.com/repos/jasonPenner83/aircraft-radar-parked/releases/tags/browser-latest";
    static final String APK_NAME = "TruckBrowser.apk";
    static final String VERSION_NAME = "version.txt";
    private static final String PLAY_STORE = "com.android.vending";
    static final int SHIZUKU_REQUEST = 4713;

    interface Progress {
        void onProgress(int percent);
    }

    static final class Release {
        int versionCode;
        String apkUrl;
        long size;
    }

    private static final String UA = "TruckBrowser (Android)";

    private Updater() {}

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(15_000);
        c.setRequestProperty("User-Agent", UA);
        try {
            if (c.getResponseCode() / 100 != 2) throw new Exception("GitHub answered " + c.getResponseCode());
            return readAll(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    static Release latest() throws Exception {
        JSONObject rel = new JSONObject(get(RELEASE_API));
        JSONArray assets = rel.getJSONArray("assets");
        Release r = new Release();
        String versionUrl = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            String name = a.optString("name");
            if (APK_NAME.equals(name)) {
                r.apkUrl = a.getString("browser_download_url");
                r.size = a.optLong("size");
            } else if (VERSION_NAME.equals(name)) {
                versionUrl = a.getString("browser_download_url");
            }
        }
        if (r.apkUrl == null) throw new Exception("No APK in the release yet");
        if (versionUrl != null) r.versionCode = Integer.parseInt(get(versionUrl).trim());
        return r;
    }

    static int installedVersion(Context ctx) {
        try {
            return (int) ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) {
            return 0;
        }
    }

    enum ShizukuState { NOT_RUNNING, NEEDS_PERMISSION, READY }

    static ShizukuState shizukuState() {
        try {
            if (!Shizuku.pingBinder() || Shizuku.isPreV11()) return ShizukuState.NOT_RUNNING;
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                    ? ShizukuState.READY : ShizukuState.NEEDS_PERMISSION;
        } catch (Throwable t) {
            return ShizukuState.NOT_RUNNING;
        }
    }

    /** Downloads and installs. On success Android kills the app as the update lands. */
    static void downloadAndInstall(Context ctx, Release r, Progress progress) throws Exception {
        if (shizukuState() != ShizukuState.READY) throw new Exception("Shizuku isn't running or allowed");
        File file = new File(ctx.getCacheDir(), "browser-update.apk");
        HttpURLConnection c = (HttpURLConnection) new URL(r.apkUrl).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15_000);
        c.setReadTimeout(60_000);
        c.setRequestProperty("User-Agent", UA);
        try {
            if (c.getResponseCode() / 100 != 2) throw new Exception("Download failed (" + c.getResponseCode() + ")");
            long total = c.getContentLengthLong() > 0 ? c.getContentLengthLong() : r.size;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(file)) {
                byte[] buf = new byte[128 * 1024];
                long done = 0;
                int n, last = -1;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    if (total > 0) {
                        int pct = (int) (done * 100 / total);
                        if (pct != last) {
                            last = pct;
                            progress.onProgress(pct);
                        }
                    }
                }
            }
        } finally {
            c.disconnect();
        }
        long size = file.length();
        if (size < 50_000) throw new Exception("The download looks incomplete");

        Process p = newShizukuProcess(new String[]{"sh", "-c",
                "pm install -r -t -i " + PLAY_STORE + " -S " + size});
        try (InputStream in = new FileInputStream(file); OutputStream out = p.getOutputStream()) {
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        String out = readAll(p.getInputStream());
        String err = readAll(p.getErrorStream());
        p.waitFor();
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        if (!out.contains("Success")) {
            String msg = (err + out).trim();
            throw new Exception(msg.isEmpty() ? "pm install failed" : msg);
        }
    }

    private static String readAll(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** Shizuku's newProcess is hidden in API 13 but still works. */
    private static Process newShizukuProcess(String[] cmd) throws Exception {
        java.lang.reflect.Method m = Shizuku.class.getDeclaredMethod(
                "newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        return (Process) m.invoke(null, cmd, null, null);
    }
}

package com.jason.roadtrip;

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
 * Updates the app in place from the repo's "trip-latest" release. The APK is installed through
 * Shizuku with `pm install -r -i com.android.vending`, so it keeps the Play Store installer record
 * Android Auto needs (the same thing KingInstaller does), without uninstalling first.
 */
final class Updater {
    static final String RELEASE_API =
            "https://api.github.com/repos/jasonPenner83/aircraft-radar-parked/releases/tags/trip-latest";
    /** The same files without the API, which is a different host. */
    static final String FILES =
            "https://github.com/jasonPenner83/aircraft-radar-parked/releases/download/trip-latest/";
    static final String APK_NAME = "RoadTrip.apk";
    static final String VERSION_NAME = "version.txt";
    private static final String PLAY_STORE = "com.android.vending";
    static final int SHIZUKU_REQUEST = 4712;

    interface Progress {
        void onProgress(int percent);
    }

    static final class Release {
        int versionCode;
        String apkUrl;
        long size;
    }

    private Updater() {}

    /** Asks both addresses in turn, a few times over, since a phone on the highway drops out for a moment. */
    static Release latest() throws Exception {
        Exception first = null;
        for (int i = 0; i < 6; i++) {
            try {
                return i % 2 == 0 ? fromApi() : fromFiles();
            } catch (Exception e) {
                if (first == null) first = e;
                if (i % 2 == 1 && i < 5) Thread.sleep(2_000);
            }
        }
        throw first;
    }

    private static Release fromFiles() throws Exception {
        Release r = new Release();
        r.versionCode = Integer.parseInt(com.jason.roadtrip.net.Http.INSTANCE.get(FILES + VERSION_NAME).trim());
        r.apkUrl = FILES + APK_NAME;
        return r;
    }

    private static Release fromApi() throws Exception {
        JSONObject rel = new JSONObject(com.jason.roadtrip.net.Http.INSTANCE.get(RELEASE_API));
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
        if (versionUrl != null) r.versionCode = Integer.parseInt(com.jason.roadtrip.net.Http.INSTANCE.get(versionUrl).trim());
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
        File file = new File(ctx.getCacheDir(), "trip-update.apk");
        for (int i = 1; ; i++) {
            try {
                download(r, file, progress);
                break;
            } catch (java.io.IOException e) {
                if (i == 3) throw new Exception("The connection dropped during the download. Try again in better signal.", e);
                Thread.sleep(2_000);
            }
        }
        install(file);
    }

    private static void download(Release r, File file, Progress progress) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(r.apkUrl).openConnection();
        c.setInstanceFollowRedirects(true);
        c.setConnectTimeout(15_000);
        c.setReadTimeout(60_000);
        c.setRequestProperty("User-Agent", com.jason.roadtrip.net.Http.UA);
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
                if (total > 0 && done != total) throw new java.io.IOException("Cut off");
            }
        } finally {
            c.disconnect();
        }
    }

    private static void install(File file) throws Exception {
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

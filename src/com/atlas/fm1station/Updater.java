package com.atlas.fm1station;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Updates from the project's GitHub releases (github.com/atlas-asittley/fm1-station): the latest release's tag
 * (v0.3) is compared with this app's versionName, and its .apk asset is installed with PackageInstaller over the
 * old app (same signing key, higher versionCode), so songs and recordings stay where they are.
 */
final class Updater {
    static final String LATEST = "https://api.github.com/repos/atlas-asittley/fm1-station/releases/latest";
    private static final String ACTION_DONE = "com.atlas.fm1station.INSTALL_DONE";

    static final class Release {
        String name, apk, notes;
    }

    interface Status { void say(String s); }

    private Updater() {}

    /** The newer release, or null (none, or GitHub can't be reached). Blocking. */
    static Release check(String currentName) {
        try {
            JSONObject o = new JSONObject(new String(get(LATEST), StandardCharsets.UTF_8));
            Release r = new Release();
            r.name = o.getString("tag_name").replaceFirst("^v", "");
            r.notes = o.optString("body", "").trim();
            JSONArray assets = o.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.getString("name").endsWith(".apk")) r.apk = a.getString("browser_download_url");
            }
            return r.apk != null && newer(r.name, currentName) ? r : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** "0.10" > "0.9": compares dotted numbers. */
    static boolean newer(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("[^0-9].*$", "")); } catch (Exception e) { return 0; }
    }

    /** Downloads and hands the APK to Android's installer, which asks the user to confirm. Blocking. */
    static void install(Context ctx, Release r, Status st) throws IOException {
        st.say("Downloading version " + r.name + "…");
        HttpURLConnection c = open(r.apk);
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(ctx.getPackageName());
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = c.getInputStream(); OutputStream out = s.openWrite("app.apk", 0, c.getContentLengthLong())) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent done = new Intent(ACTION_DONE).setPackage(ctx.getPackageName());
            PendingIntent pend = PendingIntent.getBroadcast(ctx, id, done, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            st.say("Installing… confirm on the screen that pops up.");
            s.commit(pend.getIntentSender());
        } finally {
            c.disconnect();
        }
    }

    /** Listens for the installer's answers: shows its confirm screen, reports failures. */
    static BroadcastReceiver register(Context ctx, Status st) {
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                int code = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); c.startActivity(confirm); }
                } else if (code != PackageInstaller.STATUS_SUCCESS) {
                    String m = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                    st.say("The update didn't install" + (m != null ? ": " + m : "."));
                }
            }
        };
        ctx.registerReceiver(r, new IntentFilter(ACTION_DONE), Context.RECEIVER_NOT_EXPORTED);
        return r;
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(4000);
        c.setReadTimeout(15000);
        c.setUseCaches(false);
        c.setInstanceFollowRedirects(true);
        if (c.getResponseCode() != 200) { c.disconnect(); throw new IOException("Update server said " + c.getResponseCode()); }
        return c;
    }

    private static byte[] get(String url) throws IOException {
        HttpURLConnection c = open(url);   // the API answers JSON by default
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        } finally {
            c.disconnect();
        }
    }
}

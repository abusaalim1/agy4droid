package com.agy.update;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.agy.theme.ThemeManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * In-app update check for this fork (owner's own addition, 2026-12-14).
 *
 * On launch, asks GitHub for the latest release of abusaalim1/agy4droid and,
 * if it is newer than the installed build, shows a native dialog in the app's
 * own light/dark theme with Update / Later buttons. Update opens the APK
 * download (falling back to the release page) in the browser.
 *
 * Fail-silent by design: offline, API errors, or malformed responses never
 * surface to the user and never block the app. Checked at most once per
 * process, so a dismissed popup does not nag again in the same session.
 */
public final class UpdateChecker {

    private static final String TAG = "UpdateChecker";
    private static final String LATEST_RELEASE_API =
            "https://api.github.com/repos/abusaalim1/agy4droid/releases/latest";
    private static final String RELEASES_PAGE =
            "https://github.com/abusaalim1/agy4droid/releases/latest";

    private static volatile boolean checkedThisSession = false;

    private UpdateChecker() {
    }

    /** Fire-and-forget; safe to call from the main thread. */
    public static void checkOnce(final Activity activity, final ThemeManager themeManager) {
        if (activity == null || checkedThisSession) {
            return;
        }
        checkedThisSession = true;
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    check(activity, themeManager);
                } catch (Throwable t) {
                    Log.i(TAG, "update check skipped: " + t.getMessage());
                }
            }
        }, "AgyUpdateCheck");
        worker.setDaemon(true);
        worker.start();
    }

    private static void check(Activity activity, ThemeManager themeManager) throws Exception {
        String installed = installedVersion(activity);
        if (installed == null) {
            return;
        }
        JSONObject release = fetchLatestRelease();
        if (release == null) {
            return;
        }
        String tag = release.optString("tag_name", "").trim();
        String latest = stripLeadingV(tag);
        if (latest.isEmpty() || compareVersions(latest, installed) <= 0) {
            Log.i(TAG, "up to date: installed=" + installed + " latest=" + latest);
            return;
        }
        String notes = cleanNotes(release.optString("body", ""));
        String downloadUrl = apkDownloadUrl(release);
        if (downloadUrl == null || downloadUrl.isEmpty()) {
            downloadUrl = release.optString("html_url", RELEASES_PAGE);
        }
        final String latestVersion = latest;
        final String message = buildMessage(installed, latest, notes);
        final String url = downloadUrl;
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                showDialog(activity, themeManager, latestVersion, message, url);
            }
        });
    }

    private static void showDialog(Activity activity, ThemeManager themeManager,
                                   String latestVersion, String message, String url) {
        try {
            if (activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            boolean dark = themeManager == null || themeManager.isDark();
            int theme = dark
                    ? android.R.style.Theme_Material_Dialog_Alert
                    : android.R.style.Theme_Material_Light_Dialog_Alert;
            new AlertDialog.Builder(activity, theme)
                    .setTitle("Update available")
                    .setMessage(message)
                    .setPositiveButton("Update", (dialog, which) -> openUrl(activity, url))
                    .setNegativeButton("Later", null)
                    .setCancelable(true)
                    .show();
            Log.i(TAG, "update popup shown for v" + latestVersion);
        } catch (Throwable t) {
            Log.i(TAG, "update popup not shown: " + t.getMessage());
        }
    }

    private static void openUrl(Activity activity, String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            activity.startActivity(intent);
        } catch (Throwable t) {
            Log.i(TAG, "cannot open update url: " + t.getMessage());
        }
    }

    private static String buildMessage(String installed, String latest, String notes) {
        StringBuilder sb = new StringBuilder();
        sb.append("Antigravity v").append(latest)
                .append(" is available. You are on v").append(installed).append(".");
        if (!notes.isEmpty()) {
            sb.append("\n\n").append(notes);
        }
        return sb.toString();
    }

    /** Trim release notes to a short plain-text summary for the dialog. */
    static String cleanNotes(String body) {
        if (body == null) {
            return "";
        }
        String text = body
                .replaceAll("(?m)^#{1,6}\\s*", "")
                .replaceAll("\\*\\*([^*]+)\\*\\*", "$1")
                .replaceAll("`([^`]+)`", "$1")
                .replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1")
                .replaceAll("(?m)^\\s*[-*]\\s+", "\u2022 ")
                .trim();
        if (text.length() > 500) {
            text = text.substring(0, 500).trim() + "\u2026";
        }
        return text;
    }

    private static String apkDownloadUrl(JSONObject release) {
        JSONArray assets = release.optJSONArray("assets");
        if (assets == null) {
            return null;
        }
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) {
                continue;
            }
            String name = asset.optString("name", "");
            if (name.toLowerCase().endsWith(".apk")) {
                return asset.optString("browser_download_url", null);
            }
        }
        return null;
    }

    private static JSONObject fetchLatestRelease() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(LATEST_RELEASE_API).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "Antigravity-Android");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            try (InputStream in = conn.getInputStream();
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line);
                }
            }
            return new JSONObject(sb.toString());
        } catch (Throwable t) {
            Log.i(TAG, "release fetch failed: " + t.getMessage());
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String installedVersion(Activity activity) {
        try {
            PackageInfo info = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0);
            return info.versionName == null ? null : stripLeadingV(info.versionName.trim());
        } catch (Throwable t) {
            return null;
        }
    }

    static String stripLeadingV(String version) {
        if (version == null) {
            return "";
        }
        String v = version.trim();
        if (v.startsWith("v") || v.startsWith("V")) {
            v = v.substring(1);
        }
        return v;
    }

    /** Numeric dotted-version compare: returns >0 if a is newer than b. */
    static int compareVersions(String a, String b) {
        String[] pa = a.split("[^0-9]+");
        String[] pb = b.split("[^0-9]+");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int na = i < pa.length ? parsePart(pa[i]) : 0;
            int nb = i < pb.length ? parsePart(pb[i]) : 0;
            if (na != nb) {
                return na - nb;
            }
        }
        return 0;
    }

    private static int parsePart(String part) {
        try {
            return part.isEmpty() ? 0 : Integer.parseInt(part);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}

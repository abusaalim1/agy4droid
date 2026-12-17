package com.agy.update;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.agy.theme.ThemeManager;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * In-app update check for this fork (owner's own addition, 2026-12-14).
 *
 * On launch and on resume, asks GitHub for the latest release of
 * abusaalim1/agy4droid and, if it is newer than the installed build, shows a
 * native dialog in the app's own light/dark theme with Update / Later
 * buttons. Update opens the APK download in the browser.
 *
 * The version probe uses the github.com/releases/latest redirect (302 ->
 * /releases/tag/vX.Y.Z), NOT api.github.com: the unauthenticated API allows
 * only 60 requests/hour per IP, which mobile carrier NAT shares across many
 * users, so the API check silently failed with 403 for real users and the
 * popup never appeared (found 2026-12-17). The redirect has no such limit.
 *
 * Fail-silent by design: offline or malformed responses never surface to the
 * user and never block the app. Attempts are throttled to one per 10 minutes
 * and a version dismissed with Later is not shown again for 24 hours.
 */
public final class UpdateChecker {

    private static final String TAG = "UpdateChecker";
    private static final String RELEASES_PAGE =
            "https://github.com/abusaalim1/agy4droid/releases/latest";
    private static final String DOWNLOAD_BASE =
            "https://github.com/abusaalim1/agy4droid/releases/download/";
    private static final long MIN_ATTEMPT_INTERVAL_MS = 10 * 60 * 1000L;
    private static final long DISMISS_QUIET_MS = 24 * 60 * 60 * 1000L;
    private static final String PREFS = "agy_update";
    private static final String KEY_DISMISSED_VERSION = "dismissed_version";
    private static final String KEY_DISMISSED_AT = "dismissed_at";

    private static volatile long lastAttemptMs = 0;
    private static volatile boolean dialogShowing = false;

    private UpdateChecker() {
    }

    /** Fire-and-forget; safe to call from the main thread (launch + resume). */
    public static void checkOnce(final Activity activity, final ThemeManager themeManager) {
        if (activity == null || dialogShowing) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastAttemptMs < MIN_ATTEMPT_INTERVAL_MS) {
            return;
        }
        lastAttemptMs = now;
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
        String tag = fetchLatestTag();
        String latest = stripLeadingV(tag == null ? "" : tag.trim());
        if (latest.isEmpty() || compareVersions(latest, installed) <= 0) {
            Log.i(TAG, "up to date: installed=" + installed + " latest=" + latest);
            return;
        }
        if (wasDismissedRecently(activity, latest)) {
            Log.i(TAG, "update v" + latest + " dismissed recently, staying quiet");
            return;
        }
        String notes = "";
        String downloadUrl = DOWNLOAD_BASE + "v" + latest + "/Antigravity.apk";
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
            dialogShowing = true;
            AlertDialog dialog = new AlertDialog.Builder(activity, theme)
                    .setTitle("Update available")
                    .setMessage(message)
                    .setPositiveButton("Update", (d, which) -> openUrl(activity, url))
                    .setNegativeButton("Later",
                            (d, which) -> rememberDismissal(activity, latestVersion))
                    .setCancelable(true)
                    .create();
            dialog.setOnDismissListener(d -> dialogShowing = false);
            dialog.show();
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

    /**
     * Latest release tag via the github.com redirect:
     * GET /releases/latest -> 302 Location: .../releases/tag/vX.Y.Z.
     * No API token and no per-IP API rate limit involved.
     */
    private static String fetchLatestTag() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(RELEASES_PAGE).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "Antigravity-Android");
            int code = conn.getResponseCode();
            String location = conn.getHeaderField("Location");
            if ((code == 301 || code == 302 || code == 303 || code == 307 || code == 308)
                    && location != null) {
                int idx = location.lastIndexOf("/tag/");
                if (idx >= 0) {
                    return location.substring(idx + 5).trim();
                }
            }
            Log.i(TAG, "release redirect probe: HTTP " + code + " location=" + location);
            return null;
        } catch (Throwable t) {
            Log.i(TAG, "release fetch failed: " + t.getMessage());
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static boolean wasDismissedRecently(Activity activity, String version) {
        try {
            SharedPreferences prefs =
                    activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String dismissed = prefs.getString(KEY_DISMISSED_VERSION, "");
            long at = prefs.getLong(KEY_DISMISSED_AT, 0);
            return version.equals(dismissed)
                    && System.currentTimeMillis() - at < DISMISS_QUIET_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void rememberDismissal(Activity activity, String version) {
        try {
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_DISMISSED_VERSION, version)
                    .putLong(KEY_DISMISSED_AT, System.currentTimeMillis())
                    .apply();
        } catch (Throwable ignored) {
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

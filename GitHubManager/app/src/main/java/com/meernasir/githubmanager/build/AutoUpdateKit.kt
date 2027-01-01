package com.meernasir.githubmanager.build

/**
 * Auto Update kit (version 12). These files are committed to  .github/ghm-autoupdate/  of a repository when
 * Auto Update is switched on (and refreshed when the kit version changes). At build time the workflow adds
 * the matching update checker to the build only: Android app (inject.py), NVDA add-on, Python, Lua,
 * Java / Kotlin (release.py). The repository's own source files are not changed.
 * '§' stands for a dollar sign and '¤¤¤' for three double quotes, so Kotlin raw strings stay valid.
 */
const val KIT_DIR = ".github/ghm-autoupdate"
const val KIT_VERSION = "12"

private fun dec(s: String): String = s.replace('§', '$').replace("¤¤¤", "\"\"\"")

fun autoUpdateKitFiles(): Map<String, String> = mapOf(
    "VERSION" to KIT_VERSION + "\n",
    "inject.py" to dec(INJECT_PY),
    "GhmProvider.java" to dec(GHM_PROVIDER_JAVA),
    "GhmSettingsActivity.java" to dec(GHM_SETTINGS_JAVA),
    "GhmJobService.java" to dec(GHM_JOB_JAVA),
    "release.py" to dec(RELEASE_PY),
    "unzip.py" to dec(UNZIP_PY),
    "nvda_ghmUpdate.py" to dec(NVDA_PLUGIN_PY),
    "ghm_update.py" to dec(PY_UPDATER),
    "GhmUpdate.java" to dec(JVM_UPDATER)
)

private const val INJECT_PY = """# GitHub Manager Auto Update (kit version 10): runs inside the GitHub Actions build, before the APK is compiled.
# It adds the update checker to the app module for this build only. Your repository files are not changed.
# If something does not fit, it only prints a warning: the APK is still built (without Auto Update) and no release is made.
import glob
import os
import re
import sys

repo = os.environ.get("GITHUB_REPOSITORY", "")
run = int(os.environ.get("GITHUB_RUN_NUMBER", "1") or 1)
version = re.sub(r"[^0-9A-Za-z._+-]", "", (os.environ.get("GHM_VERSION", "") or "").strip())
kit = os.path.dirname(os.path.abspath(__file__))
root = os.getcwd()
SKIPDIRS = {".git", "build", ".gradle", "node_modules", "APK", "ghm_dist"}
APP_MARKS = ("com.android.application", "android.application", "androidApplication", "applicationId")


def give_up(msg):
    print("::warning::Auto Update was not added to this build: " + msg)
    print("Auto Update was not added to this build: " + msg)
    env = os.environ.get("GITHUB_ENV")
    if env:
        with open(env, "a") as f:
            f.write("GHM_INJECT=failed\n")
    sys.exit(0)


def read(p):
    with open(p, encoding="utf-8", errors="ignore") as f:
        return f.read()


def gradle_of(d):
    for n in ("build.gradle.kts", "build.gradle"):
        p = os.path.join(d, n)
        if os.path.isfile(p):
            return p
    return None


def main():
    found = []
    for dp, dn, fn in os.walk(root):
        dn[:] = [x for x in dn if x not in SKIPDIRS]
        if "AndroidManifest.xml" not in fn:
            continue
        norm = dp.replace("\\", "/")
        if norm.endswith("/src/main"):
            mod = os.path.dirname(os.path.dirname(dp))
            java_root = os.path.join(dp, "java")
        else:
            src = os.path.join(dp, "src")  # old layout: AndroidManifest.xml in the module folder, code in src/
            if os.path.isdir(src) and not os.path.isdir(os.path.join(src, "main")):
                mod, java_root = dp, src
            else:
                continue
        g = gradle_of(mod)
        if not g:
            continue
        score = (2 if any(m in read(g) for m in APP_MARKS) else 0) + (1 if "<application" in read(os.path.join(dp, "AndroidManifest.xml")) else 0)
        if score == 0:
            continue
        found.append((-score, mod.count(os.sep), mod, dp, java_root, g))
    if not found:
        give_up("no Android app module was found (a folder with build.gradle and AndroidManifest.xml). Auto Update works with Android Gradle apps.")
    found.sort()
    _, _, mod, mdir, java_root, gradle = found[0]
    print("Auto Update: app module =", mod)

    # 1. manifest: permissions, provider, background job, "Check for updates" screen
    mf = os.path.join(mdir, "AndroidManifest.xml")
    t = read(mf)
    if "com.ghm.autoupdate" not in t:
        perms = ""
        for p in ("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE",
                  "android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.POST_NOTIFICATIONS",
                  "android.permission.RECEIVE_BOOT_COMPLETED"):
            if p not in t:
                perms += '\n    <uses-permission android:name="' + p + '" />'
        t = re.sub(r"(<manifest[^>]*>)", lambda m: m.group(1) + perms, t, count=1)
        prefs_filter = ""
        if "APPLICATION_PREFERENCES" not in t:
            prefs_filter = ('\n            <intent-filter>\n                <action android:name="android.intent.action.APPLICATION_PREFERENCES" />'
                            '\n                <category android:name="android.intent.category.DEFAULT" />\n            </intent-filter>\n        ')
        block = (
            '\n        <provider android:name="com.ghm.autoupdate.GhmProvider" android:authorities="§{applicationId}.ghm.autoupdate" android:exported="false" android:grantUriPermissions="true" />'
            '\n        <service android:name="com.ghm.autoupdate.GhmJobService" android:permission="android.permission.BIND_JOB_SERVICE" android:exported="false" />'
            '\n        <activity android:name="com.ghm.autoupdate.GhmSettingsActivity" android:label="Check for updates" android:exported="true" android:theme="@android:style/Theme.DeviceDefault.Light">'
            + prefs_filter + '</activity>\n    '
        )
        if "</application>" not in t:
            give_up("AndroidManifest.xml has no application element.")
        t = t.replace("</application>", block + "</application>", 1)
        with open(mf, "w", encoding="utf-8") as f:
            f.write(t)

    # 2. the update checker itself
    d = os.path.join(java_root, "com", "ghm", "autoupdate")
    os.makedirs(d, exist_ok=True)
    for n in ("GhmProvider.java", "GhmSettingsActivity.java", "GhmJobService.java"):
        src = read(os.path.join(kit, n)).replace("__GHM_REPO__", repo)
        with open(os.path.join(d, n), "w", encoding="utf-8") as f:
            f.write(src)

    # 3. version name and build number (every build is higher than the one before)
    gt = read(gradle)
    kts = gradle.endswith(".kts")
    extra = []
    if version:
        m = re.search(r"(?m)^(\s*versionName\s*=?\s*[\"'])([^\"'\n§]*)([\"'])", gt)
        if m:
            gt = gt[: m.start(2)] + version + gt[m.end(2):]
            print("Auto Update: versionName ->", version)
        else:
            extra.append(("versionName", '"' + version + '"'))
    m = re.search(r"(?m)^(\s*versionCode\s*=?\s*)(\d+)", gt)
    if m:
        new = int(m.group(2)) + run
        gt = gt[: m.start(2)] + str(new) + gt[m.end(2):]
        print("Auto Update: versionCode", m.group(2), "->", new)
    else:
        # versionCode comes from a variable or a version catalog: set it in an extra block at the end of the file
        extra.append(("versionCode", str(10000 + run)))
        print("Auto Update: versionCode is not a plain number, it is set to", 10000 + run)
    if extra:
        lines = "".join("        %s %s%s\n" % (k, "= " if kts else "", v) for k, v in extra)
        gt = gt.rstrip("\n") + "\n\nandroid {\n    defaultConfig {\n" + lines + "    }\n}\n"
    with open(gradle, "w", encoding="utf-8") as f:
        f.write(gt)
    print("Auto Update: added for", repo)


try:
    main()
except SystemExit:
    raise
except Exception as e:
    give_up("unexpected problem (%s: %s)" % (e.__class__.__name__, e))
"""

private const val GHM_PROVIDER_JAVA = """package com.ghm.autoupdate;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.drawable.Icon;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GitHub Manager Auto Update (kit version 12).
 * Added to the app automatically at build time. It
 *  - checks the latest GitHub Release of this repository every time the app is opened (and again every 30 minutes),
 *  - keeps retrying with growing pauses, and as soon as the network comes back, if a check failed,
 *  - remembers a found update, so it is shown even when the phone is offline at the next start,
 *  - shows What's new, downloads the APK inside the app and opens the Android installer,
 *  - adds a "Check for updates" screen (app settings link in Android App info, and a long-press launcher shortcut).
 * It is a ContentProvider, so it starts by itself and also serves the downloaded APK to the installer.
 */
public class GhmProvider extends ContentProvider {
    private static final String REPO = "__GHM_REPO__";
    private static final String PREFS = "ghm_autoupdate";
    private static final String APK_NAME = "update.apk";
    private static final long RECHECK_MS = 30L * 60L * 1000L;

    /** Result of a check. */
    public static class Info {
        public long code;
        public String name = "";
        public String notes = "";
        public String url = "";
        public long size;
        public String sha256 = "";
        public String betaHash = "";
    }

    public interface Callback {
        /** info is null when there is no release; error is null when the check worked. */
        void done(Info info, String error);
    }

    private static class HttpError extends IOException {
        final int code;
        HttpError(int code) { super("HTTP " + code); this.code = code; }
    }

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static Application app;
    private static Activity current;
    private static boolean checking = false;     // a check for a new version is running
    private static boolean downloading = false;   // the new APK is being downloaded
    private static Info offerPending = null;      // a newer version is known: its dialog is shown until it is installed
    private static int started = 0;               // started activities: 0 -> 1 means the app came to the foreground
    private static long lastCheckStart = 0;
    private static AlertDialog permDialog;
    private static boolean cancelDownload = false;
    private static int failCount = 0;
    private static long nextTry = 0;

    private static File readyApk;
    private static boolean installWanted = false;
    private static AlertDialog shown;
    private static Activity shownOwner;

    @Override
    public boolean onCreate() {
        Context c = getContext();
        if (c != null) hook(c, 0);
        return true;
    }

    private static void hook(final Context c, final int tries) {
        Context a = c.getApplicationContext();
        if (a instanceof Application) {
            register((Application) a);
        } else if (tries < 40) {
            UI.postDelayed(new Runnable() {
                @Override public void run() { hook(c, tries + 1); }
            }, 250);
        }
    }

    // ------------------------------------------------------------ public helpers

    /** Opens the "Check for updates" screen. Call this from your own settings screen if you like. */
    public static void openUpdateScreen(Context c) {
        Intent i = new Intent(c, GhmSettingsActivity.class);
        if (!(c instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }

    public static long installedCode() {
        try {
            PackageInfo pi = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
            return pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    public static String installedName() {
        try {
            PackageInfo pi = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /** Checks now (own thread) and reports on the UI thread. */
    public static void checkNow(final Callback cb) {
        new Thread(new Runnable() {
            @Override public void run() {
                Info r = null;
                String err = null;
                try {
                    r = fetch();
                } catch (Exception e) {
                    err = e.getMessage() == null ? "unknown error" : e.getMessage();
                }
                final Info ri = r;
                final String re = err;
                UI.post(new Runnable() {
                    @Override public void run() { cb.done(ri, re); }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------ start up

    private static void register(Application a) {
        if (app != null) return;
        app = a;
        a.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle b) { }
            @Override public void onActivityStarted(Activity activity) {
                started++;
                if (started == 1) foregroundEntry(); // the app was opened (or came back): look for an update right now
            }
            @Override public void onActivityResumed(Activity activity) {
                current = activity;
                askNotifyOnce(activity);
                if (readyApk != null && installWanted) {
                    tryInstall(activity);
                    return;
                }
                if (activity instanceof GhmSettingsActivity) return;
                ensureOfferShown();
                // a long session: look again every 30 minutes
                if (!checking && System.currentTimeMillis() - lastCheckStart > RECHECK_MS) startCheck();
            }
            @Override public void onActivityPaused(Activity activity) {
                if (current == activity) current = null;
            }
            @Override public void onActivityStopped(Activity activity) {
                started = Math.max(0, started - 1);
            }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle b) { }
            @Override public void onActivityDestroyed(Activity activity) {
                if (shown != null && shownOwner == activity) {
                    try { shown.dismiss(); } catch (Exception ignored) { }
                    shown = null;
                    shownOwner = null;
                }
            }
        });
        watchNetwork(a);
        addShortcut(a);
        scheduleBackgroundCheck(a);
    }

    /** When the phone gets a connection and the last check failed, check again right away. */
    private static void watchNetwork(Application a) {
        try {
            ConnectivityManager cm = (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkRequest rq = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
            cm.registerNetworkCallback(rq, new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    UI.post(new Runnable() {
                        @Override public void run() {
                            if (failCount > 0 && !checking && current != null) startCheck();
                        }
                    });
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /** Long-press the app icon on the home screen: "Check for updates". */
    private static void addShortcut(Application a) {
        if (Build.VERSION.SDK_INT < 25) return;
        try {
            ShortcutManager sm = (ShortcutManager) a.getSystemService(Context.SHORTCUT_SERVICE);
            Intent i = new Intent(a, GhmSettingsActivity.class);
            i.setAction(Intent.ACTION_VIEW);
            ShortcutInfo si = new ShortcutInfo.Builder(a, "ghm_check_update")
                .setShortLabel("Check for updates")
                .setLongLabel("Check for updates")
                .setIcon(Icon.createWithResource(a, a.getApplicationInfo().icon))
                .setIntent(i)
                .build();
            sm.addDynamicShortcuts(Collections.singletonList(si));
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ check

    private static SharedPreferences prefs() {
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The app came to the foreground (fresh start, or reopened): load the known update and check again at once. */
    private static void foregroundEntry() {
        loadStoredOffer();
        if (!checking && System.currentTimeMillis() - lastCheckStart > 10000L) startCheck();
    }

    /**
     * An update that is known stays on screen until it is installed: if its dialog is not showing (it was closed by
     * a screen change, or the user came back from the installer), it is shown again.
     */
    private static void ensureOfferShown() {
        Info o = offerPending;
        if (o == null) return;
        if (o.code <= installedCode()) {
            offerPending = null;
            return;
        }
        Activity act = current;
        if (act == null || act.isFinishing() || act instanceof GhmSettingsActivity) return;
        if (downloading) return;
        if (shown != null && shown.isShowing()) return;
        if (permDialog != null && permDialog.isShowing()) return;
        showOffer(o);
    }

    private static void startCheck() {
        if (app == null) return;
        checking = true;
        lastCheckStart = System.currentTimeMillis();
        new Thread(new Runnable() {
            @Override public void run() {
                Info r = null;
                boolean ok = true;
                try {
                    r = fetch();
                } catch (Exception e) {
                    ok = false;
                }
                final Info ri = r;
                final boolean fine = ok;
                UI.post(new Runnable() {
                    @Override public void run() { finished(ri, fine); }
                });
            }
        }).start();
    }

    private static void finished(Info info, boolean ok) {
        checking = false;
        long now = System.currentTimeMillis();
        if (!ok) {
            failCount++;
            long wait = Math.min(15000L << Math.min(failCount - 1, 6), 10L * 60L * 1000L);
            nextTry = now + wait;
            UI.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!checking && current != null && System.currentTimeMillis() >= nextTry) startCheck();
                }
            }, wait + 500);
            return;
        }
        failCount = 0;
        nextTry = now + RECHECK_MS;
        if (info == null || info.code <= installedCode()) {
            offerPending = null;
            prefs().edit().remove("offer").apply();
            return;
        }
        storeOffer(info);
        offerPending = info;
        ensureOfferShown();
    }

    private static void storeOffer(Info i) {
        try {
            JSONObject o = new JSONObject();
            o.put("code", i.code).put("name", i.name).put("notes", i.notes).put("url", i.url).put("size", i.size).put("sha", i.sha256);
            prefs().edit().putString("offer", o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** An update found earlier is remembered, so it is shown at the next start even without internet. */
    private static void loadStoredOffer() {
        try {
            String st = prefs().getString("offer", null);
            if (st == null) return;
            JSONObject o = new JSONObject(st);
            Info i = new Info();
            i.code = o.getLong("code");
            i.name = o.optString("name");
            i.notes = o.optString("notes");
            i.url = o.optString("url");
            i.size = o.optLong("size");
            i.sha256 = o.optString("sha");
            if (i.code > installedCode()) {
                offerPending = i;
            } else {
                offerPending = null;
                prefs().edit().remove("offer").apply();
            }
        } catch (Exception ignored) {
        }
    }

    public static boolean betaEnabled() {
        try { return prefs().getBoolean("beta", false); } catch (Exception e) { return false; }
    }

    public static void setBeta(boolean on) {
        try {
            SharedPreferences.Editor e = prefs().edit().putBoolean("beta", on);
            if (!on) e.remove("beta_hash");
            e.apply();
        } catch (Exception ignored) { }
    }

    static String betaHashOf(String code) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(("ghm-beta:" + code).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static final String BETA_URL_PART = "/releases/download/beta/";

    /**
     * Turns beta on for this phone. The beta version is for testers: when the developer protected it with a code,
     * the tester must type that code here. Without the right code beta stays off and no beta update is offered.
     * [done] runs on the UI thread with null on success or a message.
     */
    public static void enableBeta(final Activity act, final Callback done) {
        new Thread(new Runnable() {
            @Override public void run() {
                Info b = null;
                String err = null;
                try {
                    b = fetchFrom("https://github.com/" + REPO + BETA_URL_PART, false);
                } catch (Exception e) {
                    err = "Could not check the beta version (" + (e.getMessage() == null ? "no connection" : e.getMessage()) + ")";
                }
                final Info beta = b;
                final String e2 = err;
                UI.post(new Runnable() {
                    @Override public void run() {
                        if (e2 != null) { done.done(null, e2); return; }
                        if (beta == null) { done.done(null, "No beta version is published yet."); return; }
                        if (beta.betaHash.length() == 0) {
                            prefs().edit().putBoolean("beta", true).putString("beta_hash", "").apply();
                            done.done(null, null);
                            return;
                        }
                        askBetaCode(act, beta.betaHash, done);
                    }
                });
            }
        }).start();
    }

    private static void askBetaCode(final Activity act, final String expected, final Callback done) {
        final android.widget.EditText input = new android.widget.EditText(act);
        input.setHint("Beta code");
        input.setSingleLine(true);
        new AlertDialog.Builder(act)
            .setTitle("Beta code")
            .setMessage("The beta version is for testers. Type the beta code you were given.")
            .setView(input)
            .setCancelable(false)
            .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { done.done(null, "Beta stays off."); }
            })
            .setPositiveButton("Continue", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    String h = betaHashOf(input.getText().toString().trim());
                    if (h.equalsIgnoreCase(expected)) {
                        prefs().edit().putBoolean("beta", true).putString("beta_hash", h).apply();
                        done.done(null, null);
                    } else {
                        done.done(null, "That beta code is not correct. Beta stays off.");
                    }
                }
            })
            .show();
    }

    /** Newest release: stable, and beta too when this tester switched beta on with the right code. */
    private static Info fetch() throws Exception {
        if (app == null || REPO.length() < 3) return null;
        Info stable = fetchFrom("https://github.com/" + REPO + "/releases/latest/download/", true);
        if (!betaEnabled()) return stable;
        Info beta = null;
        try {
            beta = fetchFrom("https://github.com/" + REPO + BETA_URL_PART, false);
        } catch (Exception ignored) {
        }
        if (beta != null && beta.betaHash.length() > 0 && !beta.betaHash.equalsIgnoreCase(prefs().getString("beta_hash", ""))) {
            beta = null; // the developer changed the code: the tester has to enter the new one
        }
        if (beta != null && (stable == null || beta.code > stable.code)) return beta;
        return stable;
    }

    private static Info fetchFrom(String base, boolean apiFallback) throws Exception {
        try {
            String j = httpGet(base + "update.json");
            JSONObject o = new JSONObject(j);
            Info i = new Info();
            i.code = o.getLong("versionCode");
            i.name = o.optString("versionName", String.valueOf(i.code));
            i.notes = o.optString("whatsNew", "").trim();
            i.size = o.optLong("size", 0);
            i.sha256 = o.optString("sha256", "");
            i.betaHash = o.optString("betaCodeHash", "");
            String apk = o.getString("apk");
            i.url = base + URLEncoder.encode(apk, "UTF-8").replace("+", "%20");
            return i;
        } catch (HttpError e) {
            if (e.code != 404) throw e;
        } catch (org.json.JSONException ignored) {
        }
        if (!apiFallback) return null;
        // older releases without update.json: use the GitHub API
        String json;
        try {
            json = httpGet("https://api.github.com/repos/" + REPO + "/releases/latest");
        } catch (HttpError e) {
            if (e.code == 404) return null;
            throw e;
        }
        JSONObject o = new JSONObject(json);
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return null;
        String body = o.optString("body", "");
        Matcher m = Pattern.compile("versionCode:\\s*(\\d+)").matcher(body);
        if (!m.find()) return null;
        JSONArray assets = o.optJSONArray("assets");
        if (assets == null) return null;
        Info i = new Info();
        i.code = Long.parseLong(m.group(1));
        for (int k = 0; k < assets.length(); k++) {
            JSONObject a = assets.getJSONObject(k);
            if (a.optString("name", "").toLowerCase().endsWith(".apk")) {
                i.url = a.optString("browser_download_url", "");
                i.size = a.optLong("size", 0);
                break;
            }
        }
        if (i.url.length() == 0) return null;
        int cut = body.indexOf("\n---");
        i.notes = (cut >= 0 ? body.substring(0, cut) : body).trim();
        i.name = o.optString("name", o.optString("tag_name", String.valueOf(i.code)));
        return i;
    }

    private static String httpGet(String u) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "GhmAutoUpdate");
        int code = c.getResponseCode();
        if (code != 200) throw new HttpError(code);
        InputStream in = c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    // ------------------------------------------------------------ dialogs

    private static void showOffer(final Info info) {
        final Activity act = current;
        if (act == null || act.isFinishing()) return;
        if (shown != null && shown.isShowing()) return;
        cancelUpdateNotification();
        final int pad = (int) (20 * act.getResources().getDisplayMetrics().density);
        final int maxH = act.getResources().getDisplayMetrics().heightPixels * 45 / 100;
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        TextView head = new TextView(act);
        head.setText("Version " + info.name + " is available. You are using " + installedName() + ".");
        head.setTextSize(16);
        box.addView(head);
        if (info.notes.length() > 0) {
            TextView label = new TextView(act);
            label.setText("What's new:");
            label.setPadding(0, pad / 2, 0, pad / 4);
            label.setTextSize(16);
            box.addView(label);
            // long text scrolls inside its own area
            ScrollView sv = new ScrollView(act) {
                @Override protected void onMeasure(int w, int h) {
                    super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));
                }
            };
            TextView body = new TextView(act);
            body.setText(info.notes);
            body.setTextSize(15);
            body.setTextIsSelectable(true);
            sv.addView(body);
            box.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        shownOwner = act;
        shown = new AlertDialog.Builder(act)
            .setTitle("Update available")
            .setCancelable(false)
            .setView(box)
            .setPositiveButton("Update", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { startDownload(act, info); }
            })
            .show();
    }

    /** Asks once for the notification permission, so the background check can tell the user about a new version. */
    private static void askNotifyOnce(Activity a) {
        try {
            if (Build.VERSION.SDK_INT >= 33 && !prefs().getBoolean("asked_notify", false)
                && a.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                prefs().edit().putBoolean("asked_notify", true).apply();
                a.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 4712);
            }
        } catch (Throwable ignored) {
        }
    }

    /** Downloads the APK with a progress dialog, then opens the installer. */
    public static void startDownload(final Activity act, final Info info) {
        if (downloading) return;
        File old = new File(new File(app.getCacheDir(), "ghm_update"), APK_NAME);
        if (old.exists() && info.size > 0 && old.length() == info.size && prefs().getLong("downloaded_code", -1) == info.code) {
            readyApk = old;
            showDownloaded(act);
            return;
        }
        downloading = true;
        cancelDownload = false;
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 32, 48, 16);
        final TextView text = new TextView(act);
        text.setText("Downloading update...");
        final ProgressBar bar = new ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        box.addView(text);
        box.addView(bar);
        final AlertDialog dlg = new AlertDialog.Builder(act)
            .setTitle("Updating")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { cancelDownload = true; }
            })
            .create();
        dlg.show();
        shown = dlg;
        shownOwner = act;
        final String url = info.url;
        final long expected = info.size;
        new Thread(new Runnable() {
            @Override public void run() {
                File dir = new File(app.getCacheDir(), "ghm_update");
                dir.mkdirs();
                final File out = new File(dir, APK_NAME);
                String error = null;
                try {
                    if (out.exists()) out.delete();
                    long have = 0;
                    long total = expected;
                    long lastPost = 0;
                    int tries = 0;
                    boolean finished = false;
                    // a big APK: when the connection drops, it continues from where it stopped (up to 8 tries)
                    while (!finished) {
                        if (cancelDownload) throw new IOException("cancelled");
                        tries++;
                        try {
                            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                            c.setConnectTimeout(20000);
                            c.setReadTimeout(30000);
                            c.setRequestProperty("User-Agent", "GhmAutoUpdate");
                            if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
                            int code = c.getResponseCode();
                            boolean append = false;
                            if (code == 206 && have > 0) {
                                append = true;
                            } else if (code == 200) {
                                have = 0; // the whole file comes (also when the server cannot continue)
                            } else {
                                throw new IOException("HTTP " + code);
                            }
                            long len = c.getContentLength();
                            if (len > 0) total = have + len;
                            InputStream in = c.getInputStream();
                            FileOutputStream fos = new FileOutputStream(out, append);
                            try {
                                byte[] buf = new byte[128 * 1024];
                                int n;
                                while ((n = in.read(buf)) > 0) {
                                    if (cancelDownload) throw new IOException("cancelled");
                                    fos.write(buf, 0, n);
                                    have += n;
                                    long now = System.currentTimeMillis();
                                    if (total > 0 && now - lastPost > 300) {
                                        lastPost = now;
                                        final int pct = (int) (have * 100 / total);
                                        final long dn = have;
                                        final long tt = total;
                                        UI.post(new Runnable() {
                                            @Override public void run() {
                                                bar.setProgress(pct);
                                                text.setText("Downloading update... " + pct + "% (" + (dn / 1024 / 1024) + " MB of " + (tt / 1024 / 1024) + " MB)");
                                            }
                                        });
                                    }
                                }
                            } finally {
                                try { fos.close(); } catch (IOException ignored) { }
                                try { in.close(); } catch (IOException ignored) { }
                            }
                            if (total > 0 && have < total) throw new IOException("the connection ended early");
                            finished = true;
                        } catch (IOException e) {
                            if ("cancelled".equals(e.getMessage()) || tries >= 8) throw e;
                            try { Thread.sleep(Math.min(1500L * tries, 8000L)); } catch (InterruptedException ie) { throw new IOException("cancelled"); }
                        }
                    }
                    if (expected > 0 && out.length() != expected) throw new IOException("incomplete download");
                    if (info.sha256.length() == 64 && !info.sha256.equalsIgnoreCase(sha256Of(out))) {
                        throw new IOException("the downloaded file is damaged (checksum does not match)");
                    }
                } catch (Exception e) {
                    error = e.getMessage() == null ? "download failed" : e.getMessage();
                    out.delete();
                }
                final String err = error;
                UI.post(new Runnable() {
                    @Override public void run() {
                        downloading = false;
                        try { dlg.dismiss(); } catch (Exception ignored) { }
                        shown = null;
                        shownOwner = null;
                        if (err != null) {
                            if (!"cancelled".equals(err) && app != null) {
                                Toast.makeText(app, "Update failed: " + err + ". Please try again.", Toast.LENGTH_LONG).show();
                            }
                            return;
                        }
                        readyApk = out;
                        prefs().edit().putLong("downloaded_code", info.code).apply();
                        showDownloaded(current != null ? current : act);
                    }
                });
            }
        }).start();
    }

    /** 100% downloaded: tell the user, then Close or Install. */
    private static void showDownloaded(final Activity act) {
        if (act == null || act.isFinishing() || readyApk == null) return;
        if (shown != null && shown.isShowing()) {
            try { shown.dismiss(); } catch (Exception ignored) { }
        }
        shownOwner = act;
        shown = new AlertDialog.Builder(act)
            .setTitle("Update downloaded")
            .setMessage("The update was downloaded successfully. Tap Install to install it over the current version, or Close to install it later.")
            .setCancelable(false)
            .setNegativeButton("Close", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { installWanted = false; }
            })
            .setPositiveButton("Install", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    // The dialog is still on screen while this runs. tryInstall() refuses to start while a dialog is
                    // showing, which made the first tap on Install do nothing. Close it first, then install.
                    try { d.dismiss(); } catch (Exception ignored) { }
                    shown = null;
                    installWanted = true;
                    UI.post(new Runnable() {
                        @Override public void run() { tryInstall(act); }
                    });
                }
            })
            .show();
    }

    /** Opens the Android installer. Asks for "Allow from this source" first when that permission is missing. */
    private static void tryInstall(final Activity act) {
        if (readyApk == null || !installWanted || act == null || act.isFinishing()) return;
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            if (permDialog != null && permDialog.isShowing()) return;
            permDialog = new AlertDialog.Builder(act)
                .setTitle("Allow installing updates")
                .setMessage("Android needs your permission to install the update. Tap Open settings, switch on Allow from this source, then come back: the installer opens by itself.")
                .setPositiveButton("Open settings", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.getPackageName()));
                        act.startActivity(i);
                    }
                })
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { installWanted = false; }
                })
                .setCancelable(false)
                .show();
            return;
        }
        installWanted = false;
        try {
            Uri uri = Uri.parse("content://" + act.getPackageName() + ".ghm.autoupdate/" + APK_NAME);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                act.startActivity(i);
            } catch (android.content.ActivityNotFoundException e) {
                Intent j = new Intent(Intent.ACTION_INSTALL_PACKAGE);
                j.setData(uri);
                j.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                act.startActivity(j);
            }
        } catch (Exception e) {
            Toast.makeText(act, "Could not open the installer: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static void cancelUpdateNotification() {
        try {
            ((NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(4712);
        } catch (Throwable ignored) {
        }
    }

    private static String sha256Of(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            in.close();
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    // ------------------------------------------------------------ background check (every 12 hours)

    /** Used by the background job: the newer release, or null. Never shows a dialog. */
    static Info checkSilently() {
        try {
            Info i = fetch();
            if (i != null && i.code > installedCode()) {
                storeOffer(i);
                return i;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static void notifyUpdate(Context c, Info i) {
        try {
            if (Build.VERSION.SDK_INT >= 33
                && c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) return;
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (sp.getLong("notified", -1) == i.code) return; // one notification per version
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel("ghm_update", "App updates", NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent open = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            if (open == null) open = new Intent(c, GhmSettingsActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            int flags = Build.VERSION.SDK_INT >= 23 ? (PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT) : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(c, 0, open, flags);
            CharSequence appName = c.getApplicationInfo().loadLabel(c.getPackageManager());
            String line = "Version " + i.name + " is ready. Open the app to update.";
            String notes = i.notes.length() > 400 ? i.notes.substring(0, 400) + "..." : i.notes;
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, "ghm_update") : new Notification.Builder(c);
            b.setSmallIcon(c.getApplicationInfo().icon)
                .setContentTitle(appName + ": update available")
                .setContentText(line)
                .setStyle(new Notification.BigTextStyle().bigText(notes.length() > 0 ? line + "\n\nWhat's new:\n" + notes : line))
                .setContentIntent(pi)
                .setAutoCancel(true);
            nm.notify(4712, b.build());
            sp.edit().putLong("notified", i.code).apply();
        } catch (Throwable ignored) {
        }
    }

    private static void scheduleBackgroundCheck(Application a) {
        if (Build.VERSION.SDK_INT < 24) return;
        try {
            NotificationManager nm = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.cancel(4712); // the app is open: the update dialog tells the user
        } catch (Throwable ignored) {
        }
        try {
            JobScheduler js = (JobScheduler) a.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            js.cancel(4711); // jobs of earlier versions (12 hours, 1 hour)
            js.cancel(4713);
            if (js.getPendingJob(4714) != null) return;
            ComponentName cn = new ComponentName(a, GhmJobService.class);
            try {
                js.schedule(new JobInfo.Builder(4714, cn)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(30L * 60L * 1000L)
                    .setPersisted(true)
                    .build());
            } catch (Exception e) {
                // no permission to restart after a reboot: still check every hour while the phone stays on
                js.schedule(new JobInfo.Builder(4714, cn)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(30L * 60L * 1000L)
                    .build());
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------ serves the APK to the installer

    private File apkFile() {
        return new File(new File(getContext().getCacheDir(), "ghm_update"), APK_NAME);
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = apkFile();
        if (!f.exists()) throw new FileNotFoundException("no update file");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{APK_NAME, apkFile().length()});
        return c;
    }

    @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
"""

private const val GHM_JOB_JAVA = """package com.ghm.autoupdate;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Checks for an update every 12 hours in the background and shows a notification when there is one. */
public class GhmJobService extends JobService {
    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    GhmProvider.Info i = GhmProvider.checkSilently();
                    if (i != null) GhmProvider.notifyUpdate(GhmJobService.this, i);
                } catch (Throwable ignored) {
                }
                jobFinished(params, false);
            }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
"""

private const val GHM_SETTINGS_JAVA = """package com.ghm.autoupdate;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * "Check for updates" screen. Opens from Android's App info > App settings link, from the long-press
 * shortcut on the app icon, or from GhmProvider.openUpdateScreen(context).
 */
public class GhmSettingsActivity extends Activity {
    private TextView status;
    private TextView notes;
    private Button check;
    private Button update;
    private GhmProvider.Info found;
    private boolean settingBeta = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setTitle("Check for updates");
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        sv.addView(box);

        TextView head = new TextView(this);
        head.setText("Check for updates");
        head.setTextSize(22);
        box.addView(head);

        TextView cur = new TextView(this);
        cur.setText("Your version: " + GhmProvider.installedName() + " (build " + GhmProvider.installedCode() + ")");
        cur.setPadding(0, pad / 2, 0, pad / 2);
        box.addView(cur);

        status = new TextView(this);
        status.setTextSize(18);
        box.addView(status);

        notes = new TextView(this);
        notes.setPadding(0, pad / 2, 0, pad / 2);
        box.addView(notes);

        update = new Button(this);
        update.setText("Update");
        update.setVisibility(View.GONE);
        update.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (found != null) GhmProvider.startDownload(GhmSettingsActivity.this, found);
            }
        });
        box.addView(update);

        final CheckBox beta = new CheckBox(this);
        beta.setText("Beta versions for testers (needs a beta code)");
        beta.setChecked(GhmProvider.betaEnabled());
        beta.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(final CompoundButton b, boolean on) {
                if (settingBeta) return;
                if (!on) {
                    GhmProvider.setBeta(false);
                    doCheck();
                    return;
                }
                status.setText("Checking the beta version...");
                GhmProvider.enableBeta(GhmSettingsActivity.this, new GhmProvider.Callback() {
                    @Override public void done(GhmProvider.Info info, String error) {
                        if (error != null) {
                            settingBeta = true;
                            b.setChecked(false);
                            settingBeta = false;
                            status.setText(error);
                        } else {
                            doCheck();
                        }
                    }
                });
            }
        });
        box.addView(beta);

        check = new Button(this);
        check.setText("Check again");
        check.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doCheck(); }
        });
        box.addView(check);

        setContentView(sv);
        doCheck();
    }

    private void doCheck() {
        status.setText("Checking for updates...");
        notes.setText("");
        update.setVisibility(View.GONE);
        check.setEnabled(false);
        GhmProvider.checkNow(new GhmProvider.Callback() {
            @Override public void done(GhmProvider.Info info, String error) {
                check.setEnabled(true);
                if (error != null) {
                    status.setText("Could not check for updates. Please check your internet connection and tap Check again. (" + error + ")");
                } else if (info == null || info.code <= GhmProvider.installedCode()) {
                    status.setText("You are on the latest version.");
                } else {
                    found = info;
                    status.setText("Update available: version " + info.name);
                    notes.setText(info.notes.length() > 0 ? "What's new:\n" + info.notes : "");
                    update.setVisibility(View.VISIBLE);
                }
            }
        });
    }
}
"""

private const val UNZIP_PY = """# GitHub Manager: extract uploaded zip files inside the repository (kit version 12).
# Runs in GitHub Actions after the zip was uploaded: unpacks it safely, commits the files and pushes.
# A zip can be a file in the repository (path) or, for big zips, a Release asset written release:TAG:NAME.
# Files over 95 MB cannot be stored in a git repository: they are skipped with a warning, everything else goes in.
import os
import subprocess
import sys
import tempfile
import time
import zipfile

zips = [z.strip() for z in (os.environ.get("GHM_ZIPS") or "").split("|") if z.strip()]
dest = (os.environ.get("GHM_DEST") or "").strip().strip("/")
flatten = (os.environ.get("GHM_FLATTEN") or "true").strip().lower() == "true"
root = os.getcwd()
IGNORED = ("__MACOSX/", ".git/")
MAX_FILE = 95 * 1024 * 1024


def fail(msg):
    print("::error::" + msg)
    print(msg)
    sys.exit(1)


def clean(name):
    n = name.replace("\\", "/").lstrip("/")
    parts = [p for p in n.split("/") if p not in ("", ".")]
    if not parts or ".." in parts or ":" in parts[0]:
        return None
    n = "/".join(parts)
    if any(n.startswith(i) or ("/" + i) in ("/" + n) for i in IGNORED) or parts[-1] == ".DS_Store":
        return None
    return n


def git(*args, check=True):
    print("§ git", *args)
    r = subprocess.run(["git"] + list(args), cwd=root)
    if check and r.returncode != 0:
        fail("git " + " ".join(args) + " failed")
    return r.returncode


if not zips:
    fail("No zip file was given.")

total = 0
skipped = []
done_assets = []
labels = []
for z in zips:
    remove_after = None
    if z.startswith("release:"):
        _, tag, name = z.split(":", 2)
        tmp = tempfile.mkdtemp()
        r = subprocess.run(["gh", "release", "download", tag, "-p", name, "-D", tmp, "--clobber"])
        zp = os.path.join(tmp, name)
        if r.returncode != 0 or not os.path.isfile(zp):
            fail("Could not download the zip from the release %s." % tag)
        done_assets.append((tag, name))
        labels.append(name)
    else:
        z = z.strip("/")
        zp = os.path.join(root, *z.split("/"))
        if not os.path.isfile(zp):
            fail("The zip file was not found in the repository: " + z)
        remove_after = zp
        labels.append(os.path.basename(z))
    try:
        zf = zipfile.ZipFile(zp)
    except zipfile.BadZipFile:
        fail(z + " is not a valid zip file.")
    with zf:
        entries = []
        for info in zf.infolist():
            if info.is_dir():
                continue
            n = clean(info.filename)
            if n is None:
                continue
            entries.append((info, n))
        tops = {n.split("/")[0] for _, n in entries if "/" in n}
        single = ""
        if flatten and len(tops) == 1 and all("/" in n for _, n in entries):
            single = next(iter(tops)) + "/"
        base = os.path.join(root, *dest.split("/")) if dest else root
        count = 0
        for info, n in entries:
            rel = n[len(single):] if single and n.startswith(single) else n
            if not rel:
                continue
            if info.file_size > MAX_FILE:
                skipped.append(rel)
                print("::warning::Skipped %s (%d MB): GitHub does not accept files over 100 MB." % (rel, info.file_size // (1024 * 1024)))
                continue
            target = os.path.realpath(os.path.join(base, *rel.split("/")))
            if not target.startswith(os.path.realpath(base) + os.sep):
                fail("Unsafe path in the zip: " + info.filename)
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with zf.open(info) as src, open(target, "wb") as out:
                while True:
                    chunk = src.read(1024 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
            total += 1
            count += 1
            if count % 500 == 0:
                print("Extracted %d files of %s..." % (count, labels[-1]))
    if remove_after:
        os.remove(remove_after)
    print("Extracted", labels[-1])

print("Files written:", total, "| skipped (over 95 MB):", len(skipped))
git("config", "user.name", "github-actions[bot]")
git("config", "user.email", "41898282+github-actions[bot]@users.noreply.github.com")
git("add", "-A")
pushed = False
if git("diff", "--cached", "--quiet", check=False) == 0:
    print("Nothing changed.")
    pushed = True
else:
    git("commit", "-m", "Extract %s [skip ci]" % ", ".join(labels))
    for _ in range(3):
        subprocess.run(["git", "pull", "--rebase", "--autostash"], cwd=root)
        if subprocess.run(["git", "push"], cwd=root).returncode == 0:
            pushed = True
            break
        time.sleep(3)
if not pushed:
    fail("Could not push the extracted files.")
for tag, name in done_assets:
    subprocess.run(["gh", "release", "delete-asset", tag, name, "--yes"])  # the zip was only the way here
print("Done." + (" %d file(s) over 95 MB were skipped." % len(skipped) if skipped else ""))
"""

private const val RELEASE_PY = """# GitHub Manager: build and publish an update release (kit version 10).
# Runs inside GitHub Actions for NVDA add-ons, Python, Lua and Java/Kotlin (JVM) projects.
# It adds the update checker to the build only (your repository files are not committed), sets the version,
# builds the file users download, and publishes a GitHub Release that the update checker reads.
import ast
import glob
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import zipfile

kind = os.environ.get("GHM_KIND", "")
version = (os.environ.get("GHM_VERSION") or "1.0").strip()
notes = os.environ.get("GHM_NOTES") or ""
repo = os.environ.get("GITHUB_REPOSITORY", "")
run_no = int(os.environ.get("GITHUB_RUN_NUMBER", "1") or 1)
branch = os.environ.get("GHM_BRANCH", "")
dry = bool(os.environ.get("GHM_DRY"))
publish_it = (os.environ.get("GHM_PUBLISH", "true").strip().lower() != "false")
channel = (os.environ.get("GHM_CHANNEL") or "stable").strip().lower()
beta_hash = (os.environ.get("GHM_BETA_HASH") or "").strip().lower() if channel == "beta" else ""
kit = os.path.dirname(os.path.abspath(__file__))
root = os.getcwd()
dist = os.path.join(root, "ghm_dist")
SKIP = {".git", ".github", "ghm_dist", "ghm_work", "ghm_builds", "ghm_pyi", "__pycache__", ".idea", "node_modules", ".venv", "venv", ".gradle", "ghm_update_backup"}
repo_name = (repo.split("/")[-1] if repo else "app") or "app"


def fail(msg):
    print("::error::" + msg)
    print(msg)
    sys.exit(1)


def read(p):
    with open(p, encoding="utf-8", errors="ignore") as f:
        return f.read()


def write(p, text):
    os.makedirs(os.path.dirname(p) or ".", exist_ok=True)
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def kit_text(name):
    return read(os.path.join(kit, name)).replace("__GHM_REPO__", repo)


def files(exts=None):
    for dp, dn, fn in os.walk(root):
        dn[:] = [d for d in dn if d not in SKIP]
        for f in sorted(fn):
            if exts is None or f.lower().endswith(exts):
                yield os.path.join(dp, f)


def depth(p):
    return os.path.relpath(p, root).count(os.sep)


def shallowest(paths):
    paths = sorted(paths, key=lambda p: (depth(p), p))
    return paths[0] if paths else None


def run(cmd, cwd=None):
    print("§", " ".join(cmd))
    if dry:
        return
    r = subprocess.run(cmd, cwd=cwd or root)
    if r.returncode != 0:
        fail("Command failed: " + " ".join(cmd))


def zip_dir(src, out):
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        for dp, dn, fn in os.walk(src):
            dn[:] = [d for d in dn if d not in SKIP]
            for f in sorted(fn):
                if f.endswith((".pyc", ".nvda-addon")) or os.path.abspath(os.path.join(dp, f)) == os.path.abspath(out):
                    continue
                if os.path.abspath(dp) == os.path.abspath(src) and f == "update.json":
                    continue
                full = os.path.join(dp, f)
                z.write(full, os.path.relpath(full, src).replace(os.sep, "/"))


def levels_up(d):
    return os.path.relpath(d, root).count(os.sep) + 1 if os.path.abspath(d) != os.path.abspath(root) else 0


# ------------------------------------------------------------------ NVDA add-on
def build_nvda():
    bv = shallowest([p for p in files(".py") if os.path.basename(p) == "buildVars.py"])
    if bv:
        project = os.path.dirname(bv)
        t = read(bv)
        t2 = re.sub(r'("addon_version"\s*:\s*)(["\']).*?\2', lambda m: m.group(1) + '"' + version + '"', t)
        t2 = re.sub(r'(?m)^(\s*addon_version\s*=\s*)(["\']).*?\2', lambda m: m.group(1) + '"' + version + '"', t2)
        write(bv, t2)
        write(os.path.join(project, "addon", "globalPlugins", "ghmUpdate", "__init__.py"), kit_text("nvda_ghmUpdate.py"))
        run([sys.executable, "-m", "pip", "install", "scons", "markdown"])
        run(["scons"], cwd=project)
        built = sorted(glob.glob(os.path.join(project, "*.nvda-addon")), key=os.path.getmtime)
        if not built and not dry:
            fail("scons did not create a .nvda-addon file")
        return built[-1] if built else os.path.join(dist, repo_name + "-" + version + ".nvda-addon")
    mf = shallowest([p for p in files() if os.path.basename(p).lower() == "manifest.ini"])
    if not mf:
        bundles = sorted(files(".nvda-addon"), key=os.path.getmtime)
        if not bundles:
            fail("No manifest.ini, buildVars.py or .nvda-addon file found: this does not look like an NVDA add-on.")
        work = os.path.join(root, "ghm_work", "addon")
        os.makedirs(work, exist_ok=True)
        with zipfile.ZipFile(bundles[-1]) as z:
            z.extractall(work)
        print("Auto Update: using the add-on file", os.path.relpath(bundles[-1], root))
        mf = os.path.join(work, "manifest.ini")
        if not os.path.isfile(mf):
            fail("The .nvda-addon file has no manifest.ini.")
    addon_root = os.path.dirname(mf)
    m = read(mf)
    if re.search(r"(?mi)^version\s*=", m):
        m = re.sub(r"(?mi)^(version\s*=).*§", lambda x: x.group(1) + " " + version, m)
    else:
        m = m.rstrip("\n") + "\nversion = " + version + "\n"
    write(mf, m)
    nm = re.search(r"(?mi)^name\s*=\s*(.+?)\s*§", m)
    name = re.sub(r"[^0-9A-Za-z._-]", "", nm.group(1).strip('"')) if nm else repo_name
    write(os.path.join(addon_root, "globalPlugins", "ghmUpdate", "__init__.py"), kit_text("nvda_ghmUpdate.py"))
    out = os.path.join(dist, (name or repo_name) + "-" + version + ".nvda-addon")
    zip_dir(addon_root, out)
    return out


# ------------------------------------------------------------------ Python
def find_py_entry():
    cands = [p for p in files(".py") if os.path.basename(p) not in ("setup.py", "conftest.py") and not os.path.basename(p).startswith(("ghm_", "test_"))]
    by_name = {}
    for p in cands:
        by_name.setdefault(os.path.basename(p), []).append(p)
    for n in ("main.py", "app.py", "__main__.py", "run.py", "cli.py", repo_name + ".py"):
        if n in by_name:
            return shallowest(by_name[n])
    mains = [p for p in cands if re.search(r"__name__\s*==\s*['\"]__main__['\"]", read(p))]
    return shallowest(mains)


def patch_py(path):
    src = read(path)
    if "ghm_update" in src:
        return
    lines = src.split("\n")
    at = 0
    while at < len(lines) and at < 2 and lines[at].startswith("#") and (lines[at].startswith("#!") or "coding" in lines[at]):
        at += 1
    try:
        tree = ast.parse(src)
        for i, node in enumerate(tree.body):
            is_doc = i == 0 and isinstance(node, ast.Expr) and isinstance(getattr(node, "value", None), ast.Constant) and isinstance(node.value.value, str)
            is_future = isinstance(node, ast.ImportFrom) and node.module == "__future__"
            if is_doc or is_future:
                at = max(at, node.end_lineno)
            else:
                break
    except SyntaxError:
        pass
    block = ["try:  # GitHub Manager Auto Update", "    import ghm_update", "    ghm_update.auto()", "except Exception:", "    pass"]
    write(path, "\n".join(lines[:at] + block + lines[at:]))


def build_python():
    entry = find_py_entry()
    if not entry:
        fail("No main Python file found (main.py, app.py or a file with if __name__ == '__main__').")
    d = os.path.dirname(entry)
    write(os.path.join(d, "ghm_update.py"), kit_text("ghm_update.py"))
    write(os.path.join(d, "ghm_version.py"), 'VERSION = "%s"\nROOT_UP = %d\n' % (version, levels_up(d)))
    patch_py(entry)
    print("Auto Update: entry =", os.path.relpath(entry, root))
    out = os.path.join(dist, repo_name + "-" + version + ".zip")
    zip_dir(root, out)
    return out


# ------------------------------------------------------------------ Lua
def lua_entry():
    lua = [p for p in files(".lua") if os.path.basename(p) not in ("ghm_update.lua", "ghm_version.lua")]
    by_name = {}
    for p in lua:
        by_name.setdefault(os.path.basename(p), []).append(p)
    for n in ("main.lua", "init.lua", "app.lua", "run.lua", repo_name + ".lua"):
        if n in by_name:
            return shallowest(by_name[n])

    def is_module(p):
        lines = [l.strip() for l in read(p).split("\n") if l.strip() and not l.strip().startswith("--")]
        return bool(lines) and lines[-1].startswith("return")

    programs = [p for p in lua if not is_module(p)] or lua
    programs.sort(key=lambda p: (depth(p), -os.path.getsize(p), p))
    return programs[0] if programs else None


LUA_HOOK = ('pcall(function() local d = (debug.getinfo(1, "S").source:match("^@(.*)[/\\\\]") or "."); '
            'package.path = d .. "/?.lua;" .. package.path; require("ghm_update").auto() end) -- GitHub Manager Auto Update')


def make_bundle(out):
    ¤¤¤One file with every project file: @@GHM <length> <path> newline, the bytes, newline. The Lua updater needs no unzip.¤¤¤
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with open(out, "wb") as o:
        for p in files():
            rel = os.path.relpath(p, root).replace(os.sep, "/")
            if rel == "update.json" or rel.endswith(".nvda-addon"):
                continue
            data = open(p, "rb").read()
            o.write(("@@GHM %d %s\n" % (len(data), rel)).encode("utf-8"))
            o.write(data)
            o.write(b"\n")


def build_lua():
    entry = lua_entry()
    if not entry:
        fail("No .lua file found.")
    d = os.path.dirname(entry)
    write(os.path.join(d, "ghm_update.lua"), kit_text("ghm_update.lua"))
    v = version.replace("\\", "\\\\").replace('"', '\\"')
    write(os.path.join(d, "ghm_version.lua"), 'return { version = "%s", root_up = %d }\n' % (v, levels_up(d)))
    src = read(entry)
    if "ghm_update" not in src:
        lines = src.split("\n")
        at = 1 if lines and lines[0].startswith("#") else 0
        lines.insert(at, LUA_HOOK)
        write(entry, "\n".join(lines))
    print("Auto Update: entry =", os.path.relpath(entry, root))
    bundle = os.path.join(dist, repo_name + "-" + version + ".ghmbundle")
    make_bundle(bundle)
    zip_dir(root, os.path.join(dist, repo_name + "-" + version + ".zip"))
    return bundle, [os.path.join(dist, repo_name + "-" + version + ".zip")]


# ------------------------------------------------------------------ Java / Kotlin (JVM)
JAVA_MAIN = re.compile(r"(public\s+static\s+void\s+main\s*\([^)]*\)\s*(?:throws\s+[\w.,\s]+)?\{)")
KOTLIN_MAIN = re.compile(r"(fun\s+main\s*\([^)]*\)\s*(?::\s*Unit\s*)?\{)")


def build_jvm():
    main_file, is_kt = None, False
    for p in sorted(files((".java", ".kt")), key=lambda p: (depth(p), p)):
        t = read(p)
        if p.endswith(".java") and JAVA_MAIN.search(t):
            main_file, is_kt = p, False
            break
        if p.endswith(".kt") and KOTLIN_MAIN.search(t):
            main_file, is_kt = p, True
            break
    if not main_file:
        fail("No main() found in the .java or .kt files.")
    rel = main_file.replace(os.sep, "/")
    if "/src/main/" in rel:
        mod = rel.split("/src/main/")[0]
        mod = mod if mod else root
    else:
        fail("Expected the standard folder layout src/main/java (or src/main/kotlin).")
    mod = os.path.normpath(mod)
    write(os.path.join(mod, "src", "main", "java", "ghm", "GhmUpdate.java"), kit_text("GhmUpdate.java"))
    write(os.path.join(mod, "src", "main", "resources", "ghm_version.txt"), version + "\n")
    t = read(main_file)
    if "GhmUpdate" not in t:
        if is_kt:
            t = KOTLIN_MAIN.sub(lambda m: m.group(1) + " try { ghm.GhmUpdate.auto() } catch (t: Throwable) { }", t, count=1)
        else:
            t = JAVA_MAIN.sub(lambda m: m.group(1) + " try { ghm.GhmUpdate.auto(); } catch (Throwable ghmIgnored) { }", t, count=1)
        write(main_file, t)
    print("Auto Update: main =", os.path.relpath(main_file, root))
    build_dir = None
    for d in (mod, root):
        if os.path.isfile(os.path.join(d, "pom.xml")) or os.path.isfile(os.path.join(d, "build.gradle")) or os.path.isfile(os.path.join(d, "build.gradle.kts")):
            build_dir = d
            break
    if not build_dir:
        fail("No pom.xml or build.gradle found.")
    if os.path.isfile(os.path.join(build_dir, "pom.xml")):
        run(["mvn", "-B", "-q", "-DskipTests", "package"], cwd=build_dir)
    elif os.path.isfile(os.path.join(build_dir, "gradlew")):
        run(["bash", "gradlew", "build", "-x", "test", "--no-daemon"], cwd=build_dir)
    else:
        run(["gradle", "build", "-x", "test", "--no-daemon"], cwd=build_dir)
    jars = []
    for pat in ("**/target/*.jar", "**/build/libs/*.jar"):
        jars += glob.glob(os.path.join(build_dir, pat), recursive=True)
    jars = [j for j in jars if not re.search(r"sources|javadoc|original|tests", os.path.basename(j), re.I)]
    if not jars:
        fail("The build did not produce a .jar file.")
    fat = [j for j in jars if re.search(r"all|shaded|with-dependencies|fat", os.path.basename(j), re.I)]
    best = max(fat or jars, key=os.path.getsize)
    os.makedirs(dist, exist_ok=True)
    out = os.path.join(dist, os.path.basename(best))
    if not dry:
        shutil.copy(best, out)
    return out if not dry else best


# ------------------------------------------------------------------ Python -> Windows .exe
def build_pyexe():
    entry = find_py_entry()
    if not entry:
        fail("No main Python file found (main.py, app.py or a file with if __name__ == '__main__').")
    run([sys.executable, "-m", "pip", "install", "pyinstaller"])
    req = os.path.join(root, "requirements.txt")
    if os.path.isfile(req):
        run([sys.executable, "-m", "pip", "install", "-r", req])
    out_dir = os.path.join(root, "ghm_pyi")
    work = os.path.join(root, "ghm_work")
    run([sys.executable, "-m", "PyInstaller", "--noconfirm", "--onefile", "--name", repo_name,
         "--distpath", out_dir, "--workpath", work, "--specpath", work, entry])
    built = sorted(glob.glob(os.path.join(out_dir, "*")), key=os.path.getmtime)
    if not built and not dry:
        fail("PyInstaller did not create a file.")
    src = built[-1] if built else os.path.join(out_dir, repo_name + ".exe")
    ext = os.path.splitext(src)[1] or ".exe"
    out = os.path.join(dist, repo_name + "-" + version + ext)
    if not dry:
        os.makedirs(dist, exist_ok=True)
        shutil.copy(src, out)
    return out


# ------------------------------------------------------------------ publish
def esc(s):
    return s.replace("\\", "\\\\").replace("\r", "").replace("\n", "\\n")


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def publish(asset, extras=()):
    name = os.path.basename(asset)
    size = os.path.getsize(asset) if os.path.exists(asset) else 0
    sha = sha256_file(asset) if os.path.exists(asset) else ""
    info = {"versionName": version, "version": version, "versionCode": run_no, "whatsNew": notes,
            "asset": name, "apk": name, "size": size, "sha256": sha, "channel": channel, "betaCodeHash": beta_hash}
    os.makedirs(dist, exist_ok=True)
    jp, tp, np_ = os.path.join(dist, "update.json"), os.path.join(dist, "update.txt"), os.path.join(dist, "notes.txt")
    write(jp, json.dumps(info, indent=2, ensure_ascii=False) + "\n")
    write(tp, "versionName=%s\nversionCode=%d\nasset=%s\nsize=%d\nsha256=%s\nbetaCodeHash=%s\nwhatsNew=%s\n" % (version, run_no, name, size, sha, beta_hash, esc(notes)))
    write(np_, (notes.strip() or "Update " + version) + "\n\n---\nversionCode: %d\n" % run_no)
    beta = channel == "beta"
    tag = "beta" if beta else "v" + re.sub(r"[^0-9A-Za-z._-]", "-", version)
    title = repo_name + " " + version + (" (beta)" if beta else "")
    print("Release", tag, "asset", name, size, "bytes", "sha256", sha[:12])
    cmd = ["gh", "release", "create", tag, asset] + list(extras) + [jp, tp, "--title", title, "--notes-file", np_]
    if beta:
        cmd.append("--prerelease")
    if branch:
        cmd += ["--target", branch]
    print("§", " ".join(cmd))
    if dry:
        return
    if beta:
        # the beta release always has the same tag: replace the old one
        subprocess.run(["gh", "release", "delete", "beta", "--yes", "--cleanup-tag"])
    if subprocess.run(cmd).returncode != 0:
        run(["gh", "release", "upload", tag, asset] + list(extras) + [jp, tp, "--clobber"])
        run(["gh", "release", "edit", tag, "--title", title, "--notes-file", np_])


def save_build(asset):
    ¤¤¤Build only (no release): keep the file in ghm_builds/ of the repository so the phone can download it.¤¤¤
    out_dir = os.path.join(root, "ghm_builds")
    if os.path.exists(asset) and os.path.getsize(asset) > 95 * 1024 * 1024:
        fail("The file is larger than 95 MB and cannot be saved in the repository. Use Publish Update Release (Release assets take up to 2 GB).")
    shutil.rmtree(out_dir, ignore_errors=True)
    os.makedirs(out_dir)
    shutil.copy(asset, out_dir)
    name = os.path.basename(asset)
    print("Build saved:", name)
    if dry:
        return
    run(["git", "config", "user.name", "github-actions[bot]"])
    run(["git", "config", "user.email", "41898282+github-actions[bot]@users.noreply.github.com"])
    run(["git", "add", "-f", "ghm_builds"])
    run(["git", "commit", "-m", "Build " + name + " [skip ci]"])
    for _ in range(3):
        subprocess.run(["git", "pull", "--rebase", "--autostash"])
        if subprocess.run(["git", "push"]).returncode == 0:
            return
        time.sleep(3)
    fail("Could not push the build to the repository.")


builders = {"nvda": build_nvda, "python": build_python, "lua": build_lua, "jvm": build_jvm, "pyexe": build_pyexe}
if kind not in builders:
    fail("Unknown project kind: " + kind)
print("Auto Update release:", kind, version)
built = builders[kind]()
main_asset = built[0] if isinstance(built, tuple) else built
if publish_it:
    publish(main_asset, built[1] if isinstance(built, tuple) else ())
else:
    save_build(main_asset)
print("Done.")
"""

private const val NVDA_PLUGIN_PY = """# -*- coding: UTF-8 -*-
# GitHub Manager Auto Update for NVDA add-ons (kit version 10).
# Added to the add-on automatically when it is built. It is a separate global plugin, so none of your own
# add-on code is changed. At NVDA start (after 30 seconds) and then every 6 hours it looks at the latest
# GitHub Release of this add-on. When a newer version exists it shows What's new and offers to download and
# install it. If the check fails (no network) it tries again with growing pauses. You can also check by hand
# from NVDA menu > Tools > "Check for updates", or assign a gesture in Input gestures.

import json
import os
import re
import tempfile
import threading
import urllib.error
import urllib.parse
import urllib.request

import addonHandler
import hashlib
import globalPluginHandler
import gui
import logHandler
import scriptHandler
import ui
import wx

REPO = "__GHM_REPO__"
FIRST_CHECK_SECONDS = 30
RECHECK_SECONDS = 6 * 60 * 60


def _read_manifest():
    root = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
    name, version = "add-on", "0"
    try:
        with open(os.path.join(root, "manifest.ini"), encoding="utf-8") as f:
            for line in f:
                m = re.match(r"\s*(name|version)\s*=\s*(.*?)\s*§", line)
                if m:
                    if m.group(1) == "name":
                        name = m.group(2).strip('"')
                    else:
                        version = m.group(2).strip('"')
    except Exception:
        logHandler.log.debugWarning("GHM update: cannot read manifest", exc_info=True)
    return name, version


def _vtuple(v):
    return tuple(int(x) for x in re.findall(r"\d+", str(v))) or (0,)


def _get(url, timeout=20):
    req = urllib.request.Request(url, headers={"User-Agent": "GhmAutoUpdate"})
    return urllib.request.urlopen(req, timeout=timeout)


def _beta_file():
    import globalVars
    return os.path.join(globalVars.appArgs.configPath, "ghmUpdate-%s.beta" % REPO.replace("/", "_"))


def _beta_hash():
    ¤¤¤The accepted beta code (as a hash) of this tester, "open" for a beta without code, or None when beta is off.¤¤¤
    try:
        with open(_beta_file(), encoding="utf-8") as f:
            return f.read().strip()
    except Exception:
        return None


def _beta_on():
    return _beta_hash() is not None


def _code_hash(code):
    return hashlib.sha256(("ghm-beta:" + code).encode("utf-8")).hexdigest()


def _fetch_from(base):
    try:
        with _get(base + "update.json") as r:
            info = json.loads(r.read().decode("utf-8"))
        info["_base"] = base
        return info
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


def _fetch_info():
    ¤¤¤Newest release (stable, and beta when switched on), or None when nothing is published yet.¤¤¤
    stable = _fetch_from("https://github.com/%s/releases/latest/download/" % REPO)
    if not _beta_on():
        return stable
    try:
        beta = _fetch_from("https://github.com/%s/releases/download/beta/" % REPO)
    except Exception:
        beta = None
    wanted = (beta or {}).get("betaCodeHash") or ""
    if beta and wanted and wanted.lower() != (_beta_hash() or "").lower():
        beta = None  # the developer changed the beta code: the tester has to enter the new one
    if beta and (not stable or _vtuple(beta.get("version") or beta.get("versionName")) > _vtuple(stable.get("version") or stable.get("versionName"))):
        return beta
    return stable


class _UpdateDialog(wx.Dialog):
    ¤¤¤What's new in a read-only, scrollable text box; one button: Update.¤¤¤

    def __init__(self, parent, title, header, notes):
        super().__init__(parent, title=title)
        sizer = wx.BoxSizer(wx.VERTICAL)
        label = wx.StaticText(self, label=header)
        label.Wrap(500)
        sizer.Add(label, 0, wx.ALL, 10)
        self.notes = None
        if notes:
            sizer.Add(wx.StaticText(self, label="What's new:"), 0, wx.LEFT | wx.RIGHT, 10)
            self.notes = wx.TextCtrl(self, value=notes, size=(520, 220), style=wx.TE_MULTILINE | wx.TE_READONLY)
            sizer.Add(self.notes, 1, wx.ALL | wx.EXPAND, 10)
        buttons = wx.BoxSizer(wx.HORIZONTAL)
        update = wx.Button(self, wx.ID_OK, label="Update")
        buttons.Add(update)
        sizer.Add(buttons, 0, wx.ALL | wx.ALIGN_RIGHT, 10)
        self.SetSizerAndFit(sizer)
        update.SetDefault()
        self.CentreOnScreen()
        (self.notes or update).SetFocus()


def _ask_update(header, notes, title):
    ¤¤¤True when the user pressed Update.¤¤¤
    try:
        gui.mainFrame.prePopup()
    except Exception:
        pass
    dlg = _UpdateDialog(gui.mainFrame, title, header, notes)
    try:
        return dlg.ShowModal() == wx.ID_OK
    finally:
        dlg.Destroy()
        try:
            gui.mainFrame.postPopup()
        except Exception:
            pass


class GlobalPlugin(globalPluginHandler.GlobalPlugin):
    def __init__(self):
        super().__init__()
        self._name, self._version = _read_manifest()
        self._fails = 0
        self._timer = None
        self._busy = False
        self._shown = None
        self._menuItem = None
        self._betaItem = None
        self.scriptCategory = self._name
        try:
            tools = gui.mainFrame.sysTrayIcon.toolsMenu
            self._menuItem = tools.Append(wx.ID_ANY, "Check for updates: %s" % self._name)
            gui.mainFrame.sysTrayIcon.Bind(wx.EVT_MENU, lambda evt: self._check(True), self._menuItem)
            self._betaItem = tools.AppendCheckItem(wx.ID_ANY, "Receive beta versions: %s" % self._name)
            self._betaItem.Check(_beta_on())
            gui.mainFrame.sysTrayIcon.Bind(wx.EVT_MENU, self._toggle_beta, self._betaItem)
        except Exception:
            logHandler.log.debugWarning("GHM update: cannot add menu item", exc_info=True)
        self._schedule(FIRST_CHECK_SECONDS)

    def terminate(self):
        try:
            if self._timer:
                self._timer.cancel()
            if self._menuItem:
                gui.mainFrame.sysTrayIcon.toolsMenu.Remove(self._menuItem)
            if self._betaItem:
                gui.mainFrame.sysTrayIcon.toolsMenu.Remove(self._betaItem)
        except Exception:
            pass
        super().terminate()

    def _toggle_beta(self, evt):
        if _beta_on():
            try:
                os.remove(_beta_file())
            except Exception:
                pass
            ui.message("Beta versions off")
            self._betaItem.Check(False)
            self._check(True)
            return
        self._betaItem.Check(False)
        ui.message("Checking the beta version")

        def worker():
            info, err = None, None
            try:
                info = _fetch_from("https://github.com/%s/releases/download/beta/" % REPO)
            except Exception as e:
                err = str(e) or e.__class__.__name__
            wx.CallAfter(self._beta_prompt, info, err)

        threading.Thread(target=worker, daemon=True).start()

    def _beta_prompt(self, info, err):
        title = "Beta versions: %s" % self._name
        if err:
            gui.messageBox("Could not check the beta version.\n(%s)" % err, title, wx.OK | wx.ICON_ERROR)
            return
        if not info:
            gui.messageBox("No beta version is published yet.", title, wx.OK | wx.ICON_INFORMATION)
            return
        wanted = (info.get("betaCodeHash") or "").lower()
        accepted = "open"
        if wanted:
            dlg = wx.TextEntryDialog(gui.mainFrame, "The beta version is for testers. Type the beta code you were given.", title)
            try:
                gui.mainFrame.prePopup()
            except Exception:
                pass
            ok = dlg.ShowModal() == wx.ID_OK
            code = dlg.GetValue().strip()
            dlg.Destroy()
            try:
                gui.mainFrame.postPopup()
            except Exception:
                pass
            if not ok:
                return
            if _code_hash(code) != wanted:
                gui.messageBox("That beta code is not correct. Beta stays off.", title, wx.OK | wx.ICON_ERROR)
                return
            accepted = wanted
        try:
            with open(_beta_file(), "w", encoding="utf-8") as f:
                f.write(accepted)
        except Exception:
            logHandler.log.warning("GHM update: cannot save the beta setting", exc_info=True)
            return
        self._betaItem.Check(True)
        ui.message("Beta versions on")
        self._check(True)

    @scriptHandler.script(description="Check for updates of this add-on")
    def script_checkForUpdates(self, gesture):
        self._check(True)

    # ---------------------------------------------------------------- checking
    def _schedule(self, seconds):
        if self._timer:
            self._timer.cancel()
        self._timer = threading.Timer(seconds, lambda: self._check(False))
        self._timer.daemon = True
        self._timer.start()

    def _check(self, manual):
        if self._busy:
            return
        self._busy = True
        if manual:
            ui.message("Checking for updates")
        threading.Thread(target=self._worker, args=(manual,), daemon=True).start()

    def _worker(self, manual):
        info, err = None, None
        try:
            info = _fetch_info()
            logHandler.log.info("GHM update: %s installed=%s newest=%s" % (REPO, self._version, (info or {}).get("version")))
        except Exception as e:
            err = str(e) or e.__class__.__name__
            logHandler.log.info("GHM update: check failed: %s" % err)
        wx.CallAfter(self._done, info, err, manual)

    def _done(self, info, err, manual):
        self._busy = False
        if err:
            self._fails += 1
            self._schedule(min(30 * 2 ** (self._fails - 1), 600))
            if manual:
                gui.messageBox(
                    "Could not check for updates. Please check your internet connection and try again.\n(%s)" % err,
                    "Update check: %s" % self._name, wx.OK | wx.ICON_ERROR)
            return
        self._fails = 0
        self._schedule(RECHECK_SECONDS)
        newest = (info or {}).get("version") or (info or {}).get("versionName") or ""
        if info and _vtuple(newest) > _vtuple(self._version):
            if manual or self._shown != newest:
                self._shown = newest
                self._offer(info, newest)
        elif manual and not info:
            gui.messageBox("No published release was found on GitHub for %s yet.\nPublish a release from GitHub Manager first." % REPO,
                           "Update check: %s" % self._name, wx.OK | wx.ICON_INFORMATION)
        elif manual:
            gui.messageBox("You are using the latest version.\nInstalled: %s\nNewest on GitHub: %s" % (self._version, newest),
                           "Update check: %s" % self._name, wx.OK | wx.ICON_INFORMATION)

    # ---------------------------------------------------------------- installing
    def _offer(self, info, newest):
        notes = (info.get("whatsNew") or "").strip()
        header = "Version %s of %s is available. You have %s." % (newest, self._name, self._version)
        if _ask_update(header, notes, "Update available: %s" % self._name):
            asset = info.get("asset") or info.get("apk")
            ui.message("Downloading update")
            threading.Thread(target=self._download, args=(info, asset), daemon=True).start()

    def _download(self, info, asset):
        try:
            base = info.get("_base") or "https://github.com/%s/releases/latest/download/" % REPO
            url = base + urllib.parse.quote(asset)
            path = os.path.join(tempfile.gettempdir(), asset)
            digest = hashlib.sha256()
            with _get(url, 60) as r, open(path, "wb") as out:
                while True:
                    chunk = r.read(65536)
                    if not chunk:
                        break
                    out.write(chunk)
                    digest.update(chunk)
            expected = (info.get("sha256") or "").lower()
            if expected and digest.hexdigest() != expected:
                os.remove(path)
                raise IOError("the downloaded file is damaged (checksum does not match)")
            wx.CallAfter(self._install, path)
        except Exception as e:
            wx.CallAfter(gui.messageBox, "Download failed: %s\nPlease try again later." % e,
                         "Update: %s" % self._name, wx.OK | wx.ICON_ERROR)

    def _install(self, path):
        ¤¤¤Installs the downloaded add-on inside NVDA, then offers to restart NVDA so the update starts.¤¤¤
        installed = False
        try:
            bundle = addonHandler.AddonBundle(path)
            previous = None
            for addon in addonHandler.getAvailableAddons():
                if not addon.isPendingRemove and bundle.name.lower() == addon.manifest["name"].lower():
                    previous = addon
                    break
            addonHandler.installAddonBundle(bundle)
            if previous is not None:
                previous.requestRemove()
            installed = True
            logHandler.log.info("GHM update: installed %s" % path)
        except Exception:
            logHandler.log.warning("GHM update: direct install failed, using NVDA's own installer", exc_info=True)
        if installed:
            if gui.messageBox(
                "%s was updated. NVDA must restart to start the new version.\n\nRestart NVDA now?" % self._name,
                "Update installed: %s" % self._name, wx.YES_NO | wx.YES_DEFAULT | wx.ICON_QUESTION) == wx.YES:
                try:
                    import core
                    core.restart()
                except Exception:
                    logHandler.log.warning("GHM update: restart failed", exc_info=True)
                    gui.messageBox("Please restart NVDA by hand (NVDA menu, Exit, Restart).", "Update: %s" % self._name)
            return
        # NVDA's own dialogs (they also offer the restart)
        for attempt in (self._nvda_install_dialog, self._nvda_remote_install):
            try:
                if attempt(path):
                    return
            except Exception:
                logHandler.log.warning("GHM update: install method failed", exc_info=True)
        try:
            os.startfile(path)
        except Exception:
            gui.messageBox("The update was downloaded to:\n%s\nOpen this file to install it." % path,
                           "Update: %s" % self._name, wx.OK | wx.ICON_INFORMATION)

    @staticmethod
    def _nvda_install_dialog(path):
        from gui import addonGui
        addonGui.installAddon(gui.mainFrame, path)
        return True

    @staticmethod
    def _nvda_remote_install(path):
        from gui import addonGui
        addonGui.handleRemoteAddonInstall(path)
        return True
"""

private const val PY_UPDATER = """# GitHub Manager Auto Update for Python projects (kit version 10). Standard library only.
#
# Added to your project automatically when the release is built:  ghm_update.py (this file),
# ghm_version.py (the version of this build) and one line at the top of your main script that calls auto().
#   - auto() checks the latest GitHub Release in a background thread, retries after network errors,
#     remembers a found update, and prints "Update available" with What's new.
#   - python ghm_update.py check     shows if you are on the latest version
#   - python ghm_update.py update    downloads the new version and installs it over this program
#   - ghm_update.on_update = function(info)  lets a GUI program show its own dialog
# From your own code:  import ghm_update; ghm_update.check(); ghm_update.update()

import hashlib
import json
import os
import re
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

REPO = "__GHM_REPO__"
HERE = os.path.dirname(os.path.abspath(__file__))
STATE = os.path.join(HERE, "ghm_update_state.json")
on_update = None  # optional callback(info) for GUI programs

try:
    import ghm_version as _gv
    VERSION = str(_gv.VERSION)
    ROOT_UP = int(getattr(_gv, "ROOT_UP", 0))
except Exception:
    VERSION, ROOT_UP = "0", 0


def app_root():
    root = HERE
    for _ in range(ROOT_UP):
        root = os.path.dirname(root)
    return root


def _vtuple(v):
    return tuple(int(x) for x in re.findall(r"\d+", str(v))) or (0,)


def _get(url, timeout=20):
    return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "GhmAutoUpdate"}), timeout=timeout)


beta = os.environ.get("GHM_CHANNEL", "").lower() == "beta"  # set ghm_update.beta = True for beta versions
beta_code = os.environ.get("GHM_BETA_CODE", "")  # the beta code the developer gave you (set ghm_update.beta_code = "...")


def _code_hash(code):
    return hashlib.sha256(("ghm-beta:" + code).encode("utf-8")).hexdigest()


def _fetch_from(base):
    try:
        with _get(base + "update.json") as r:
            info = json.loads(r.read().decode("utf-8"))
        info["_base"] = base
        return info
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


def fetch():
    ¤¤¤Latest release info (dict) or None when the repository has no release yet. Raises on network errors.¤¤¤
    stable = _fetch_from("https://github.com/%s/releases/latest/download/" % REPO)
    if not beta:
        return stable
    try:
        b = _fetch_from("https://github.com/%s/releases/download/beta/" % REPO)
    except Exception:
        b = None
    wanted = (b or {}).get("betaCodeHash") or ""
    if b and wanted and wanted.lower() != _code_hash(beta_code):
        b = None  # wrong or missing beta code: no beta update
    if b and (not stable or _vtuple(b.get("version") or b.get("versionName")) > _vtuple(stable.get("version") or stable.get("versionName"))):
        return b
    return stable


def newer(info):
    return bool(info) and _vtuple(info.get("version") or info.get("versionName")) > _vtuple(VERSION)


def check():
    ¤¤¤Returns info when a newer version exists, otherwise None. Raises on network errors.¤¤¤
    info = fetch()
    if newer(info):
        _save(info)
        return info
    _save(None)
    return None


def _save(info):
    try:
        if info:
            with open(STATE, "w", encoding="utf-8") as f:
                json.dump(info, f)
        elif os.path.exists(STATE):
            os.remove(STATE)
    except Exception:
        pass


def _load():
    try:
        with open(STATE, encoding="utf-8") as f:
            info = json.load(f)
        return info if newer(info) else None
    except Exception:
        return None


def describe(info):
    v = info.get("version") or info.get("versionName")
    text = "Update available: version %s (you have %s)." % (v, VERSION)
    notes = (info.get("whatsNew") or "").strip()
    if notes:
        text += "\nWhat's new:\n" + notes
    return text + "\nRun:  python %s update" % os.path.basename(__file__)


def _announce(info):
    if on_update:
        try:
            on_update(info)
            return
        except Exception:
            pass
    sys.stderr.write(describe(info) + "\n")


def update(info=None, restart=False):
    ¤¤¤Downloads the newest release and extracts it over this program. Returns the new version.¤¤¤
    info = info or check()
    if not info:
        return None
    asset = info.get("asset") or info.get("apk")
    base = info.get("_base") or "https://github.com/%s/releases/latest/download/" % REPO
    url = base + urllib.parse.quote(asset)
    path = os.path.join(tempfile.gettempdir(), asset)
    last = None
    for attempt in range(3):
        try:
            digest = hashlib.sha256()
            with _get(url, 60) as r, open(path, "wb") as out:
                while True:
                    chunk = r.read(65536)
                    if not chunk:
                        break
                    out.write(chunk)
                    digest.update(chunk)
            if info.get("size") and os.path.getsize(path) != int(info["size"]):
                raise IOError("incomplete download")
            if info.get("sha256") and digest.hexdigest() != str(info["sha256"]).lower():
                raise IOError("the downloaded file is damaged (checksum does not match)")
            last = None
            break
        except Exception as e:
            last = e
            time.sleep(2 * (attempt + 1))
    if last:
        raise last
    root = app_root()
    backup = os.path.join(root, "ghm_update_backup")
    os.makedirs(backup, exist_ok=True)
    with zipfile.ZipFile(path) as z:
        for m in z.infolist():
            name = m.filename.replace("\\", "/")
            if m.is_dir() or name.startswith("/") or ".." in name.split("/") or name == "ghm_update_state.json":
                continue
            target = os.path.join(root, *name.split("/"))
            if os.path.exists(target):
                keep = os.path.join(backup, *name.split("/"))
                os.makedirs(os.path.dirname(keep), exist_ok=True)
                try:
                    with open(target, "rb") as s, open(keep, "wb") as d:
                        d.write(s.read())
                except Exception:
                    pass
            os.makedirs(os.path.dirname(target), exist_ok=True)
            with z.open(m) as s, open(target, "wb") as d:
                d.write(s.read())
    _save(None)
    newv = info.get("version") or info.get("versionName")
    sys.stderr.write("Updated to version %s. Please restart the program.\n" % newv)
    if restart:
        os.execv(sys.executable, [sys.executable] + sys.argv)
    return newv


def _loop():
    stored = _load()
    if stored:
        _announce(stored)
    fails = 0
    while True:
        try:
            info = check()
            if info and (not stored or (stored.get("version") != info.get("version"))):
                _announce(info)
            return
        except Exception:
            fails += 1
            if fails > 6:
                return
            time.sleep(min(15 * 2 ** (fails - 1), 600))


def auto(callback=None):
    ¤¤¤Starts the background check. Safe to call at the top of any program.¤¤¤
    global on_update
    if callback:
        on_update = callback
    t = threading.Thread(target=_loop, name="ghm-update", daemon=True)
    t.start()
    return t


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "check"
    try:
        if cmd == "update":
            if not update():
                print("You are on the latest version (%s)." % VERSION)
        else:
            i = check()
            print(describe(i) if i else "You are on the latest version (%s)." % VERSION)
    except Exception as e:
        print("Could not check for updates: %s" % e)
        sys.exit(1)
"""

private const val JVM_UPDATER = """package ghm;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;

/**
 * GitHub Manager Auto Update for Java and Kotlin (JVM) programs (kit version 10). JDK only, no libraries.
 * Added to your project automatically when the release is built, together with ghm_version.txt and one call
 * GhmUpdate.auto() at the start of main().
 *   - checks the latest GitHub Release in the background, retries after network errors,
 *   - remembers a found update (also shown when the next start is offline),
 *   - shows What's new and downloads the new jar next to the running one.
 * From a terminal:  java -cp yourprogram.jar ghm.GhmUpdate check   |   update
 */
public final class GhmUpdate {
    private static final String REPO = "__GHM_REPO__";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    public static final class Info {
        public String version = "";
        public String notes = "";
        public String asset = "";
        public String sha256 = "";
        public String betaHash = "";
        public String base = "";
        public long size;
    }

    private GhmUpdate() { }

    public static String currentVersion() {
        InputStream in = GhmUpdate.class.getResourceAsStream("/ghm_version.txt");
        if (in == null) return "0";
        try {
            return new String(readAll(in), UTF8).trim();
        } catch (IOException e) {
            return "0";
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\r", "").replace("\n", "\\n");
    }

    private static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char d = s.charAt(++i);
                b.append(d == 'n' ? '\n' : d);
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    private static Info parse(String text) {
        Map<String, String> m = new HashMap<String, String>();
        for (String line : text.split("\r?\n")) {
            int i = line.indexOf('=');
            if (i > 0) m.put(line.substring(0, i).trim(), line.substring(i + 1));
        }
        String v = m.get("versionName");
        if (v == null) return null;
        Info info = new Info();
        info.version = v.trim();
        info.asset = m.get("asset") != null ? m.get("asset") : (m.get("apk") != null ? m.get("apk") : "");
        info.notes = m.get("whatsNew") != null ? unescape(m.get("whatsNew")).trim() : "";
        try { info.size = Long.parseLong(m.get("size").trim()); } catch (Exception ignored) { }
        info.sha256 = m.get("sha256") != null ? m.get("sha256").trim() : "";
        info.betaHash = m.get("betaCodeHash") != null ? m.get("betaCodeHash").trim() : "";
        return info;
    }

    private static String serialize(Info i) {
        return "versionName=" + i.version + "\nasset=" + i.asset + "\nsize=" + i.size + "\nsha256=" + i.sha256 + "\nwhatsNew=" + escape(i.notes) + "\n";
    }

    private static int[] nums(String v) {
        Matcher m = Pattern.compile("\\d+").matcher(v);
        int[] r = new int[16];
        int k = 0;
        while (m.find() && k < r.length) {
            try { r[k++] = Integer.parseInt(m.group()); } catch (NumberFormatException e) { r[k++] = 0; }
        }
        return r;
    }

    public static boolean newer(Info info) {
        if (info == null) return false;
        int[] a = nums(info.version);
        int[] b = nums(currentVersion());
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return a[i] > b[i];
        }
        return false;
    }

    private static HttpURLConnection open(String u, int readMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(readMs);
        c.setRequestProperty("User-Agent", "GhmAutoUpdate");
        return c;
    }

    /** Beta versions: set the system property ghm.beta=true (or the environment variable GHM_CHANNEL=beta). */
    private static boolean beta() {
        return "true".equalsIgnoreCase(System.getProperty("ghm.beta")) || "beta".equalsIgnoreCase(System.getenv("GHM_CHANNEL"));
    }

    /** The beta code the developer gave you: -Dghm.betaCode=... or the environment variable GHM_BETA_CODE. */
    private static String betaCodeHash() {
        String code = System.getProperty("ghm.betaCode");
        if (code == null) code = System.getenv("GHM_BETA_CODE");
        if (code == null) return "";
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(("ghm-beta:" + code).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static Info fetchFrom(String base) throws IOException {
        HttpURLConnection c = open(base + "update.txt", 20000);
        int code = c.getResponseCode();
        if (code == 404) return null;
        if (code != 200) throw new IOException("HTTP " + code);
        InputStream in = c.getInputStream();
        try {
            Info i = parse(new String(readAll(in), UTF8));
            if (i != null) i.base = base;
            return i;
        } finally {
            in.close();
        }
    }

    /** Latest release (stable, and beta when switched on) or null when there is none yet. Throws on network errors. */
    public static Info fetch() throws IOException {
        Info stable = fetchFrom("https://github.com/" + REPO + "/releases/latest/download/");
        if (!beta()) return stable;
        Info b = null;
        try {
            b = fetchFrom("https://github.com/" + REPO + "/releases/download/beta/");
        } catch (IOException ignored) {
        }
        if (b != null && b.betaHash.length() > 0 && !b.betaHash.equalsIgnoreCase(betaCodeHash())) b = null; // wrong or missing beta code
        if (b != null && (stable == null || cmp(b.version, stable.version) > 0)) return b;
        return stable;
    }

    private static int cmp(String x, String y) {
        int[] a = nums(x);
        int[] b = nums(y);
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return a[i] > b[i] ? 1 : -1;
        }
        return 0;
    }

    /** Returns the release when it is newer than the running version, otherwise null. */
    public static Info check() throws IOException {
        Info i = fetch();
        return newer(i) ? i : null;
    }

    public static File appDir() {
        try {
            File f = new File(GhmUpdate.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return f.isFile() ? f.getParentFile() : new File(".");
        } catch (Exception e) {
            return new File(".");
        }
    }

    private static String sha256Of(File f) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            } finally {
                in.close();
            }
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest()) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e.getMessage());
        }
    }

    /** Downloads the new file into dir and returns it. */
    public static File download(Info info, File dir) throws IOException {
        String root = info.base.length() > 0 ? info.base : "https://github.com/" + REPO + "/releases/latest/download/";
        String link = root + URLEncoder.encode(info.asset, "UTF-8").replace("+", "%20");
        File part = new File(dir, info.asset + ".part");
        File out = new File(dir, info.asset);
        IOException last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                HttpURLConnection c = open(link, 30000);
                if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
                InputStream in = c.getInputStream();
                FileOutputStream fos = new FileOutputStream(part);
                try {
                    byte[] buf = new byte[32 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                } finally {
                    fos.close();
                    in.close();
                }
                if (info.size > 0 && part.length() != info.size) throw new IOException("incomplete download");
                if (info.sha256.length() == 64 && !info.sha256.equalsIgnoreCase(sha256Of(part))) {
                    part.delete();
                    throw new IOException("the downloaded file is damaged (checksum does not match)");
                }
                if (out.exists()) out.delete();
                if (!part.renameTo(out)) throw new IOException("could not save " + out);
                return out;
            } catch (IOException e) {
                last = e;
                try { Thread.sleep(2000L * attempt); } catch (InterruptedException ie) { break; }
            }
        }
        throw last != null ? last : new IOException("download failed");
    }

    // ------------------------------------------------------------ automatic check

    private static File cacheFile() {
        return new File(new File(System.getProperty("user.home"), ".ghm-update"), REPO.replace('/', '_') + ".txt");
    }

    private static Info readCache() {
        try {
            InputStream in = new java.io.FileInputStream(cacheFile());
            try { return parse(new String(readAll(in), UTF8)); } finally { in.close(); }
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeCache(Info i) {
        try {
            File f = cacheFile();
            f.getParentFile().mkdirs();
            if (i == null) { f.delete(); return; }
            FileOutputStream o = new FileOutputStream(f);
            try { o.write(serialize(i).getBytes(UTF8)); } finally { o.close(); }
        } catch (Exception ignored) {
        }
    }

    /** Call once at the start of main(). Never blocks and never throws. */
    public static void auto() {
        try {
            Thread t = new Thread(new Runnable() {
                @Override public void run() { loop(); }
            }, "ghm-update");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    private static void loop() {
        Info cached = readCache();
        if (cached != null && newer(cached)) tell(cached);
        int fails = 0;
        while (true) {
            try {
                Info i = check();
                if (i == null) {
                    writeCache(null);
                } else if (cached == null || !i.version.equals(cached.version)) {
                    writeCache(i);
                    tell(i);
                }
                return;
            } catch (Exception e) {
                fails++;
                if (fails > 6) return;
                try { Thread.sleep(Math.min(15000L << (fails - 1), 600000L)); } catch (InterruptedException ie) { return; }
            }
        }
    }

    private static String message(Info i) {
        String s = "Update available: version " + i.version + " (you have " + currentVersion() + ").";
        if (i.notes.length() > 0) s += "\n\nWhat's new:\n" + i.notes;
        return s;
    }

    private static void tell(final Info i) {
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println(message(i) + "\nRun: java -cp <your jar> ghm.GhmUpdate update");
            return;
        }
        try {
            SwingUtilities.invokeLater(new Runnable() {
                @Override public void run() {
                    JPanel panel = new JPanel(new BorderLayout(0, 8));
                    panel.add(new JLabel("Version " + i.version + " is available. You have " + currentVersion() + "."), BorderLayout.NORTH);
                    if (i.notes.length() > 0) {
                        JTextArea area = new JTextArea("What's new:\n" + i.notes, 10, 48);
                        area.setEditable(false);
                        area.setLineWrap(true);
                        area.setWrapStyleWord(true);
                        area.setCaretPosition(0);
                        JScrollPane scroll = new JScrollPane(area);
                        scroll.setPreferredSize(new Dimension(520, 220));
                        panel.add(scroll, BorderLayout.CENTER);
                    }
                    Object[] options = {"Update"};
                    int r = JOptionPane.showOptionDialog(null, panel, "Update available", JOptionPane.DEFAULT_OPTION,
                        JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
                    if (r == 0) {
                        new Thread(new Runnable() {
                            @Override public void run() { downloadAndTell(i); }
                        }).start();
                    }
                }
            });
        } catch (Throwable t) {
            System.err.println(message(i));
        }
    }

    private static void downloadAndTell(Info i) {
        String text;
        try {
            File f = download(i, appDir());
            text = "Downloaded " + f.getName() + " to " + f.getParent() + ".\nClose this program and start the new file.";
        } catch (IOException e) {
            text = "Download failed: " + e.getMessage() + ". Please try again later.";
        }
        final String shown = text;
        try {
            SwingUtilities.invokeLater(new Runnable() {
                @Override public void run() { JOptionPane.showMessageDialog(null, shown, "Update", JOptionPane.INFORMATION_MESSAGE); }
            });
        } catch (Throwable t) {
            System.err.println(shown);
        }
    }

    public static void main(String[] args) {
        try {
            Info i = check();
            if (i == null) {
                System.out.println("You are on the latest version (" + currentVersion() + ").");
                return;
            }
            System.out.println(message(i));
            if (args.length > 0 && "update".equals(args[0])) {
                File f = download(i, appDir());
                System.out.println("Downloaded " + f.getAbsolutePath() + ". Close this program and start the new file.");
            }
        } catch (Exception e) {
            System.out.println("Could not check for updates: " + e.getMessage());
        }
    }
}
"""

package com.meernasir.githubmanager.build

/**
 * Auto Update kit (version 4). These files are committed to  .github/ghm-autoupdate/  of a repository when
 * Auto Update is switched on (and refreshed when the kit version changes). At build time the workflow adds
 * the matching update checker to the build only: Android app (inject.py), NVDA add-on, Python, Lua,
 * Java / Kotlin (release.py). The repository's own source files are not changed.
 * '§' stands for a dollar sign and '¤¤¤' for three double quotes, so Kotlin raw strings stay valid.
 */
const val KIT_DIR = ".github/ghm-autoupdate"
const val KIT_VERSION = "4"

private fun dec(s: String): String = s.replace('§', '$').replace("¤¤¤", "\"\"\"")

fun autoUpdateKitFiles(): Map<String, String> = mapOf(
    "VERSION" to KIT_VERSION + "\n",
    "inject.py" to dec(INJECT_PY),
    "GhmProvider.java" to dec(GHM_PROVIDER_JAVA),
    "GhmSettingsActivity.java" to dec(GHM_SETTINGS_JAVA),
    "release.py" to dec(RELEASE_PY),
    "nvda_ghmUpdate.py" to dec(NVDA_PLUGIN_PY),
    "ghm_update.py" to dec(PY_UPDATER),
    "ghm_update.lua" to dec(LUA_UPDATER),
    "GhmUpdate.java" to dec(JVM_UPDATER)
)

private const val INJECT_PY = """# GitHub Manager Auto Update (kit version 3): runs inside the GitHub Actions build, before the APK is compiled.
# It adds the update checker to the app module for this build only. Your repository files are not changed.
import glob
import os
import re
import sys

repo = os.environ.get("GITHUB_REPOSITORY", "")
run = int(os.environ.get("GITHUB_RUN_NUMBER", "1") or 1)
version = (os.environ.get("GHM_VERSION", "") or "").strip()
kit = os.path.dirname(os.path.abspath(__file__))
root = os.getcwd()


def app_gradle(d):
    for n in ("build.gradle", "build.gradle.kts"):
        p = os.path.join(d, n)
        if os.path.isfile(p):
            t = open(p, encoding="utf-8", errors="ignore").read()
            if "com.android.application" in t:
                return p
    return None


found = []
for dp, dn, fn in os.walk(root):
    dn[:] = [x for x in dn if x not in (".git", "build", ".gradle", "node_modules", "APK")]
    if dp.replace("\\", "/").endswith("src/main") and "AndroidManifest.xml" in fn:
        mod = os.path.dirname(os.path.dirname(dp))
        g = app_gradle(mod)
        if g:
            found.append((mod.count(os.sep), mod, dp, g))

if not found:
    print("Auto Update: no Android app module found. Auto Update works with Android Gradle apps.")
    sys.exit(1)
found.sort()
_, mod, main, gradle = found[0]
print("Auto Update: app module =", mod)

# 1. manifest: permissions, provider, "Check for updates" screen
mf = os.path.join(main, "AndroidManifest.xml")
t = open(mf, encoding="utf-8").read()
if "com.ghm.autoupdate" not in t:
    perms = ""
    for p in ("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE", "android.permission.REQUEST_INSTALL_PACKAGES"):
        if p not in t:
            perms += '\n    <uses-permission android:name="' + p + '" />'
    t = re.sub(r"(<manifest[^>]*>)", lambda m: m.group(1) + perms, t, count=1)
    prefs_filter = ""
    if "APPLICATION_PREFERENCES" not in t:
        prefs_filter = '\n            <intent-filter>\n                <action android:name="android.intent.action.APPLICATION_PREFERENCES" />\n                <category android:name="android.intent.category.DEFAULT" />\n            </intent-filter>\n        '
    block = (
        '\n        <provider android:name="com.ghm.autoupdate.GhmProvider" android:authorities="§{applicationId}.ghm.autoupdate" android:exported="false" android:grantUriPermissions="true" />'
        '\n        <activity android:name="com.ghm.autoupdate.GhmSettingsActivity" android:label="Check for updates" android:exported="true" android:theme="@android:style/Theme.DeviceDefault.Light">'
        + prefs_filter + '</activity>\n    '
    )
    if "</application>" not in t:
        print("Auto Update: AndroidManifest.xml has no application element")
        sys.exit(1)
    t = t.replace("</application>", block + "</application>", 1)
    open(mf, "w", encoding="utf-8").write(t)

# 2. the update checker itself (every .java file of the kit)
d = os.path.join(main, "java", "com", "ghm", "autoupdate")
os.makedirs(d, exist_ok=True)
for f in [os.path.join(kit, n) for n in ("GhmProvider.java", "GhmSettingsActivity.java")]:
    src = open(f, encoding="utf-8").read().replace("__GHM_REPO__", repo)
    open(os.path.join(d, os.path.basename(f)), "w", encoding="utf-8").write(src)

gt = open(gradle, encoding="utf-8").read()

# 3. version name you typed in GitHub Manager
if version:
    m = re.search(r"(?m)^(\s*versionName\s*=?\s*[\"'])([^\"'\n]*)([\"'])", gt)
    if m:
        gt = gt[: m.start(2)] + version + gt[m.end(2):]
        print("Auto Update: versionName ->", version)
    else:
        print("Auto Update: versionName is not a plain text in", gradle, "- it was not changed")

# 4. every build must be a higher build number than the one before: versionCode = your versionCode + run number
m = re.search(r"(?m)^(\s*versionCode\s*=?\s*)(\d+)", gt)
if m:
    new = int(m.group(2)) + run
    gt = gt[: m.start(2)] + str(new) + gt[m.end(2):]
    print("Auto Update: versionCode", m.group(2), "->", new)
else:
    print("Auto Update: versionCode is not a plain number in", gradle, "- raise it yourself for every release")
open(gradle, "w", encoding="utf-8").write(gt)
print("Auto Update: added for", repo)
"""

private const val GHM_PROVIDER_JAVA = """package com.ghm.autoupdate;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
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
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GitHub Manager Auto Update (kit version 2).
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
    private static boolean working = false;
    private static boolean cancelDownload = false;
    private static boolean storedChecked = false;
    private static int failCount = 0;
    private static long nextTry = 0;
    private static long shownCode = -1;

    private static File readyApk;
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
            @Override public void onActivityStarted(Activity activity) { }
            @Override public void onActivityResumed(Activity activity) {
                current = activity;
                if (readyApk != null) {
                    tryInstall(activity);
                    return;
                }
                if (activity instanceof GhmSettingsActivity) return;
                showStoredOffer();
                if (!working && System.currentTimeMillis() >= nextTry) startCheck();
            }
            @Override public void onActivityPaused(Activity activity) {
                if (current == activity) current = null;
            }
            @Override public void onActivityStopped(Activity activity) { }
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
                            if (failCount > 0 && !working && current != null && readyApk == null) startCheck();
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

    private static void startCheck() {
        if (app == null) return;
        working = true;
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
        working = false;
        long now = System.currentTimeMillis();
        if (!ok) {
            failCount++;
            long wait = Math.min(15000L << Math.min(failCount - 1, 6), 10L * 60L * 1000L);
            nextTry = now + wait;
            UI.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!working && current != null && readyApk == null && System.currentTimeMillis() >= nextTry) startCheck();
                }
            }, wait + 500);
            return;
        }
        failCount = 0;
        nextTry = now + RECHECK_MS;
        if (info == null || info.code <= installedCode()) {
            prefs().edit().remove("offer").apply();
            return;
        }
        storeOffer(info);
        if (shownCode != info.code) showOffer(info);
    }

    private static void storeOffer(Info i) {
        try {
            JSONObject o = new JSONObject();
            o.put("code", i.code).put("name", i.name).put("notes", i.notes).put("url", i.url).put("size", i.size);
            prefs().edit().putString("offer", o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** An update found earlier is shown again at the next start even without internet. */
    private static void showStoredOffer() {
        if (storedChecked) return;
        storedChecked = true;
        try {
            String s = prefs().getString("offer", null);
            if (s == null) return;
            JSONObject o = new JSONObject(s);
            Info i = new Info();
            i.code = o.getLong("code");
            i.name = o.optString("name");
            i.notes = o.optString("notes");
            i.url = o.optString("url");
            i.size = o.optLong("size");
            if (i.code > installedCode() && shownCode != i.code) {
                showOffer(i);
            } else if (i.code <= installedCode()) {
                prefs().edit().remove("offer").apply();
            }
        } catch (Exception ignored) {
        }
    }

    /** Reads the newest release. Returns null when the repository has no release yet. */
    private static Info fetch() throws Exception {
        if (app == null || REPO.length() < 3) return null;
        try {
            String j = httpGet("https://github.com/" + REPO + "/releases/latest/download/update.json");
            JSONObject o = new JSONObject(j);
            Info i = new Info();
            i.code = o.getLong("versionCode");
            i.name = o.optString("versionName", String.valueOf(i.code));
            i.notes = o.optString("whatsNew", "").trim();
            i.size = o.optLong("size", 0);
            String apk = o.getString("apk");
            i.url = "https://github.com/" + REPO + "/releases/latest/download/"
                + URLEncoder.encode(apk, "UTF-8").replace("+", "%20");
            return i;
        } catch (HttpError e) {
            if (e.code != 404) throw e;
        } catch (org.json.JSONException ignored) {
        }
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
        shownCode = info.code;
        String msg = "Version " + info.name + " is available. You are using " + installedName() + ".";
        if (info.notes.length() > 0) {
            String n = info.notes.length() > 800 ? info.notes.substring(0, 800) + "..." : info.notes;
            msg += "\n\nWhat's new:\n" + n;
        }
        final long code = info.code;
        shownOwner = act;
        shown = new AlertDialog.Builder(act)
            .setTitle("Update available")
            .setMessage(msg)
            .setPositiveButton("Update now", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { startDownload(act, info); }
            })
            .setNegativeButton("Later", null)
            .setNeutralButton("Skip this version", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    prefs().edit().putLong("skip", code).apply();
                }
            })
            .show();
    }

    /** Downloads the APK with a progress dialog, then opens the installer. */
    public static void startDownload(final Activity act, final Info info) {
        if (working) return;
        working = true;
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
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setConnectTimeout(20000);
                    c.setReadTimeout(30000);
                    c.setRequestProperty("User-Agent", "GhmAutoUpdate");
                    int code = c.getResponseCode();
                    if (code != 200) throw new IOException("HTTP " + code);
                    final long total = c.getContentLength() > 0 ? c.getContentLength() : expected;
                    InputStream in = c.getInputStream();
                    FileOutputStream fos = new FileOutputStream(out);
                    byte[] buf = new byte[32 * 1024];
                    long done = 0;
                    long lastPost = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelDownload) throw new IOException("cancelled");
                        fos.write(buf, 0, n);
                        done += n;
                        long now = System.currentTimeMillis();
                        if (total > 0 && now - lastPost > 300) {
                            lastPost = now;
                            final int pct = (int) (done * 100 / total);
                            final long dn = done;
                            UI.post(new Runnable() {
                                @Override public void run() {
                                    bar.setProgress(pct);
                                    text.setText("Downloading update... " + pct + "% (" + (dn / 1024 / 1024) + " MB of " + (total / 1024 / 1024) + " MB)");
                                }
                            });
                        }
                    }
                    fos.flush();
                    fos.close();
                    in.close();
                    if (expected > 0 && out.length() != expected) throw new IOException("incomplete download");
                } catch (Exception e) {
                    error = e.getMessage() == null ? "download failed" : e.getMessage();
                    out.delete();
                }
                final String err = error;
                UI.post(new Runnable() {
                    @Override public void run() {
                        working = false;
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
                        Activity a = current != null ? current : act;
                        tryInstall(a);
                    }
                });
            }
        }).start();
    }

    private static void tryInstall(final Activity act) {
        if (readyApk == null || act == null || act.isFinishing()) return;
        if (shown != null && shown.isShowing()) return;
        if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
            shownOwner = act;
            shown = new AlertDialog.Builder(act)
                .setTitle("Allow installing updates")
                .setMessage("Android needs your permission to install the update. Tap Open settings, switch on Allow from this source, then come back.")
                .setPositiveButton("Open settings", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.getPackageName()));
                        act.startActivity(i);
                    }
                })
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { readyApk = null; }
                })
                .setCancelable(false)
                .show();
            return;
        }
        readyApk = null;
        try {
            Uri uri = Uri.parse("content://" + act.getPackageName() + ".ghm.autoupdate/" + APK_NAME);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
        } catch (Exception e) {
            Toast.makeText(act, "Could not open the installer: " + e.getMessage(), Toast.LENGTH_LONG).show();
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

private const val GHM_SETTINGS_JAVA = """package com.ghm.autoupdate;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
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
        update.setText("Update now");
        update.setVisibility(View.GONE);
        update.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (found != null) GhmProvider.startDownload(GhmSettingsActivity.this, found);
            }
        });
        box.addView(update);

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

private const val RELEASE_PY = """# GitHub Manager: build and publish an update release (kit version 4).
# Runs inside GitHub Actions for NVDA add-ons, Python, Lua and Java/Kotlin (JVM) projects.
# It adds the update checker to the build only (your repository files are not committed), sets the version,
# builds the file users download, and publishes a GitHub Release that the update checker reads.
import ast
import glob
import json
import os
import re
import subprocess
import sys
import zipfile

kind = os.environ.get("GHM_KIND", "")
version = (os.environ.get("GHM_VERSION") or "1.0").strip()
notes = os.environ.get("GHM_NOTES") or ""
repo = os.environ.get("GITHUB_REPOSITORY", "")
run_no = int(os.environ.get("GITHUB_RUN_NUMBER", "1") or 1)
branch = os.environ.get("GHM_BRANCH", "")
dry = bool(os.environ.get("GHM_DRY"))
kit = os.path.dirname(os.path.abspath(__file__))
root = os.getcwd()
dist = os.path.join(root, "ghm_dist")
SKIP = {".git", ".github", "ghm_dist", "ghm_work", "__pycache__", ".idea", "node_modules", ".venv", "venv", ".gradle", "ghm_update_backup"}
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
        import shutil
        shutil.copy(best, out)
    return out if not dry else best


# ------------------------------------------------------------------ publish
def esc(s):
    return s.replace("\\", "\\\\").replace("\r", "").replace("\n", "\\n")


def publish(asset, extras=()):
    name = os.path.basename(asset)
    size = os.path.getsize(asset) if os.path.exists(asset) else 0
    info = {"versionName": version, "version": version, "versionCode": run_no, "whatsNew": notes,
            "asset": name, "apk": name, "size": size}
    os.makedirs(dist, exist_ok=True)
    jp, tp, np_ = os.path.join(dist, "update.json"), os.path.join(dist, "update.txt"), os.path.join(dist, "notes.txt")
    write(jp, json.dumps(info, indent=2, ensure_ascii=False) + "\n")
    write(tp, "versionName=%s\nversionCode=%d\nasset=%s\nsize=%d\nwhatsNew=%s\n" % (version, run_no, name, size, esc(notes)))
    write(np_, (notes.strip() or "Update " + version) + "\n\n---\nversionCode: %d\n" % run_no)
    tag = "v" + re.sub(r"[^0-9A-Za-z._-]", "-", version)
    title = repo_name + " " + version
    print("Release", tag, "asset", name, size, "bytes")
    cmd = ["gh", "release", "create", tag, asset] + list(extras) + [jp, tp, "--title", title, "--notes-file", np_]
    if branch:
        cmd += ["--target", branch]
    print("§", " ".join(cmd))
    if dry:
        return
    if subprocess.run(cmd).returncode != 0:
        run(["gh", "release", "upload", tag, asset] + list(extras) + [jp, tp, "--clobber"])
        run(["gh", "release", "edit", tag, "--title", title, "--notes-file", np_])


builders = {"nvda": build_nvda, "python": build_python, "lua": build_lua, "jvm": build_jvm}
if kind not in builders:
    fail("Unknown project kind: " + kind)
print("Auto Update release:", kind, version)
built = builders[kind]()
if isinstance(built, tuple):
    publish(built[0], built[1])
else:
    publish(built)
print("Done.")
"""

private const val NVDA_PLUGIN_PY = """# -*- coding: UTF-8 -*-
# GitHub Manager Auto Update for NVDA add-ons (kit version 4).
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


def _fetch_info():
    ¤¤¤Returns the info dict of the latest release, or None when there is no release yet.¤¤¤
    try:
        with _get("https://github.com/%s/releases/latest/download/update.json" % REPO) as r:
            return json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


class GlobalPlugin(globalPluginHandler.GlobalPlugin):
    def __init__(self):
        super().__init__()
        self._name, self._version = _read_manifest()
        self._fails = 0
        self._timer = None
        self._busy = False
        self._shown = None
        self._menuItem = None
        self.scriptCategory = self._name
        try:
            tools = gui.mainFrame.sysTrayIcon.toolsMenu
            self._menuItem = tools.Append(wx.ID_ANY, "Check for updates: %s" % self._name)
            gui.mainFrame.sysTrayIcon.Bind(wx.EVT_MENU, lambda evt: self._check(True), self._menuItem)
        except Exception:
            logHandler.log.debugWarning("GHM update: cannot add menu item", exc_info=True)
        self._schedule(FIRST_CHECK_SECONDS)

    def terminate(self):
        try:
            if self._timer:
                self._timer.cancel()
            if self._menuItem:
                gui.mainFrame.sysTrayIcon.toolsMenu.Remove(self._menuItem)
        except Exception:
            pass
        super().terminate()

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
        msg = "Version %s of %s is available. You have %s." % (newest, self._name, self._version)
        if notes:
            msg += "\n\nWhat's new:\n" + notes
        msg += "\n\nDownload and install it now?"
        if gui.messageBox(msg, "Update available: %s" % self._name, wx.YES_NO | wx.ICON_QUESTION) == wx.YES:
            asset = info.get("asset") or info.get("apk")
            ui.message("Downloading update")
            threading.Thread(target=self._download, args=(asset,), daemon=True).start()

    def _download(self, asset):
        try:
            url = "https://github.com/%s/releases/latest/download/%s" % (REPO, urllib.parse.quote(asset))
            path = os.path.join(tempfile.gettempdir(), asset)
            with _get(url, 60) as r, open(path, "wb") as out:
                while True:
                    chunk = r.read(65536)
                    if not chunk:
                        break
                    out.write(chunk)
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

private const val PY_UPDATER = """# GitHub Manager Auto Update for Python projects (kit version 3). Standard library only.
#
# Added to your project automatically when the release is built:  ghm_update.py (this file),
# ghm_version.py (the version of this build) and one line at the top of your main script that calls auto().
#   - auto() checks the latest GitHub Release in a background thread, retries after network errors,
#     remembers a found update, and prints "Update available" with What's new.
#   - python ghm_update.py check     shows if you are on the latest version
#   - python ghm_update.py update    downloads the new version and installs it over this program
#   - ghm_update.on_update = function(info)  lets a GUI program show its own dialog
# From your own code:  import ghm_update; ghm_update.check(); ghm_update.update()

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


def fetch():
    ¤¤¤Latest release info (dict) or None when the repository has no release yet. Raises on network errors.¤¤¤
    try:
        with _get("https://github.com/%s/releases/latest/download/update.json" % REPO) as r:
            return json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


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
    url = "https://github.com/%s/releases/latest/download/%s" % (REPO, urllib.parse.quote(asset))
    path = os.path.join(tempfile.gettempdir(), asset)
    last = None
    for attempt in range(3):
        try:
            with _get(url, 60) as r, open(path, "wb") as out:
                while True:
                    chunk = r.read(65536)
                    if not chunk:
                        break
                    out.write(chunk)
            if info.get("size") and os.path.getsize(path) != int(info["size"]):
                raise IOError("incomplete download")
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

private const val LUA_UPDATER = """-- GitHub Manager Auto Update for Lua projects (kit version 4). Works with plain Lua 5.1 to 5.4, LuaJIT and LOVE.
-- It uses curl (or wget / PowerShell on Windows) through os.execute, so no extra Lua library is needed.
--
-- Added to your project automatically when the release is built: ghm_update.lua (this file),
-- ghm_version.lua (version of this build) and one line at the top of main.lua that calls auto().
--   require("ghm_update").auto()   starts a background refresh and shows "Update available" for an update
--                                  found earlier (never blocks your program, works offline too)
--   M.on_update = function(info)   lets your program show its own dialog (info.version, info.whatsNew)
--   M.check() / M.update(info)     manual check and install (downloads the new code and overwrites your files)
--   M.restart()                    starts the program again after an update
--   lua ghm_update.lua check|update   from a terminal
local M = {}
M.repo = "__GHM_REPO__"
M.on_update = nil

local windows = (package.config:sub(1, 1) == "\\")

local function script_dir()
  local src = debug.getinfo(1, "S").source
  if src:sub(1, 1) == "@" then
    return src:sub(2):match("^(.*)[/\\][^/\\]*§") or "."
  end
  return "."
end
M.dir = script_dir()

local vf = loadfile(M.dir .. "/ghm_version.lua")
local vinfo = (vf and vf()) or {}
M.version = tostring(vinfo.version or "0")
M.root_up = tonumber(vinfo.root_up) or 0

local function q(s)
  if windows then return '"' .. s:gsub('"', "") .. '"' end
  return "'" .. s:gsub("'", "'\\''") .. "'"
end

local function sh(cmd)
  local p = io.popen(cmd .. (windows and " 2>nul" or " 2>/dev/null"), "r")
  if not p then return nil end
  local out = p:read("*a")
  p:close()
  return out
end

local function okexec(r) return r == 0 or r == true end

local function fetch(url)
  local cmds = {
    "curl -fsSL -m 15 " .. q(url),
    "wget -qO- -T 15 " .. q(url),
  }
  if windows then
    cmds[#cmds + 1] = 'powershell -NoProfile -Command "(Invoke-WebRequest -UseBasicParsing -TimeoutSec 15 -Uri \'' .. url .. '\').Content"'
  end
  for _, c in ipairs(cmds) do
    local out = sh(c)
    if out and #out > 0 then return out end
  end
  return nil
end

local function parse(text)
  if not text or not text:find("versionName=", 1, true) then return nil end
  local t = {}
  for line in text:gmatch("[^\r\n]+") do
    local k, v = line:match("^([%w_]+)=(.*)§")
    if k then t[k] = v end
  end
  local info = { version = t.versionName, asset = t.asset or t.apk, size = tonumber(t.size) or 0 }
  info.whatsNew = (t.whatsNew or ""):gsub("\\(.)", function(c) if c == "n" then return "\n" end return c end)
  return info
end

local function vt(v)
  local r = {}
  for n in tostring(v):gmatch("%d+") do r[#r + 1] = tonumber(n) end
  return r
end

local function newer(info)
  if not info or not info.version then return false end
  local a, b = vt(info.version), vt(M.version)
  for i = 1, math.max(#a, #b) do
    local x, y = a[i] or 0, b[i] or 0
    if x ~= y then return x > y end
  end
  return false
end

local function url(name) return "https://github.com/" .. M.repo .. "/releases/latest/download/" .. name end

function M.describe(info)
  local s = "Update available: version " .. info.version .. " (you have " .. M.version .. ")."
  if info.whatsNew ~= "" then s = s .. "\nWhat's new:\n" .. info.whatsNew end
  return s
end

local function notify(info)
  if M.on_update then
    if pcall(M.on_update, info) then return end
  end
  print(M.describe(info))
end

--- Blocking check. Returns info when a newer version exists, nil when you are up to date, or nil plus an error text.
function M.check()
  local info = parse(fetch(url("update.txt")))
  if not info then return nil, "could not reach GitHub (or no release yet)" end
  if newer(info) then return info end
  return nil
end

function M.root()
  local r = M.dir
  for _ = 1, M.root_up do r = r:match("^(.*)[/\\][^/\\]*§") or r end
  return r
end

local function make_dir(path)
  if windows then
    os.execute('mkdir "' .. path:gsub("/", "\\") .. '" >nul 2>nul')
  else
    os.execute("mkdir -p " .. q(path) .. " >/dev/null 2>&1")
  end
end

--- Writes every file of the downloaded bundle over this program (no unzip needed).
local function apply_bundle(data, root)
  local pos, count = 1, 0
  while pos <= #data do
    local _, he, len, path = data:find("^@@GHM (%d+) ([^\n]+)\n", pos)
    if not he then break end
    local n = tonumber(len)
    local content = data:sub(he + 1, he + n)
    pos = he + n + 2
    if not (path:find("..", 1, true) or path:sub(1, 1) == "/" or path:find("^%a:") or path == "ghm_update_state.txt") then
      local target = root .. "/" .. path
      local dir = target:match("^(.*)/[^/]+§")
      if dir then make_dir(dir) end
      local tmp = target .. ".ghmnew"
      local f = io.open(tmp, "wb")
      if not f then return false, "cannot write " .. target end
      f:write(content)
      f:close()
      os.remove(target)
      if not os.rename(tmp, target) then return false, "cannot replace " .. target end
      count = count + 1
    end
  end
  if count == 0 then return false, "the update file was empty" end
  return true
end

--- Downloads the release and writes its files over this program. Returns true, or false plus an error text.
function M.update(info)
  if not info then
    local err
    info, err = M.check()
    if not info then return false, err or "already on the latest version" end
  end
  local file = M.dir .. "/ghm_update_download.bin"
  local link = url((info.asset:gsub(" ", "%%20")))
  local got = false
  for _, c in ipairs({
    "curl -fsSL -m 300 -o " .. q(file) .. " " .. q(link),
    "wget -q -O " .. q(file) .. " " .. q(link),
    windows and ('powershell -NoProfile -Command "Invoke-WebRequest -UseBasicParsing -Uri \'' .. link .. '\' -OutFile \'' .. file .. '\'"') or nil,
  }) do
    if okexec(os.execute(c)) then
      local f = io.open(file, "rb")
      if f then
        local size = f:seek("end")
        f:close()
        if size and size > 0 and (info.size == 0 or size == info.size) then got = true break end
      end
    end
  end
  if not got then os.remove(file) return false, "download failed" end
  local f = io.open(file, "rb")
  local data = f:read("*a")
  f:close()
  os.remove(file)
  local ok, err = apply_bundle(data, M.root())
  if not ok then return false, err end
  os.remove(M.dir .. "/ghm_update_state.txt")
  print("Updated to version " .. info.version .. ". The new code is used after a restart.")
  return true
end

--- Starts the program again (LOVE restarts itself; plain Lua starts the same script again), then ends this run.
function M.restart()
  if love and love.event and love.event.quit then
    love.event.quit("restart")
    return
  end
  if arg and arg[-1] and arg[0] then
    local cmd = q(arg[-1]) .. " " .. q(arg[0])
    for i = 1, #arg do cmd = cmd .. " " .. q(arg[i]) end
    os.execute(cmd)
    os.exit(0)
  end
end

--- Call this once at start. Never blocks.
function M.auto()
  local cache = M.dir .. "/ghm_update_state.txt"
  local f = io.open(cache, "r")
  if f then
    local info = parse(f:read("*a"))
    f:close()
    if newer(info) then notify(info) end
  end
  local link = url("update.txt")
  local cmd
  if windows then
    cmd = "start /b \"\" curl -fsSL -m 15 -o " .. q(cache) .. " " .. q(link) .. " >nul 2>nul"
  else
    cmd = "curl -fsSL -m 15 -o " .. q(cache) .. " " .. q(link) .. " >/dev/null 2>&1 &"
  end
  pcall(os.execute, cmd)
end

if arg and arg[0] and tostring(arg[0]):match("ghm_update%.lua§") then
  if arg[1] == "update" then
    local ok, err = M.update()
    if not ok then print(err) else M.restart() end
  else
    local info, err = M.check()
    if info then print(M.describe(info)) elseif err then print(err) else print("You are on the latest version (" .. M.version .. ").") end
  end
end

return M
"""

private const val JVM_UPDATER = """package ghm;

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
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/**
 * GitHub Manager Auto Update for Java and Kotlin (JVM) programs (kit version 3). JDK only, no libraries.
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
        return info;
    }

    private static String serialize(Info i) {
        return "versionName=" + i.version + "\nasset=" + i.asset + "\nsize=" + i.size + "\nwhatsNew=" + escape(i.notes) + "\n";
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

    /** Latest release or null when there is none yet. Throws on network errors. */
    public static Info fetch() throws IOException {
        HttpURLConnection c = open("https://github.com/" + REPO + "/releases/latest/download/update.txt", 20000);
        int code = c.getResponseCode();
        if (code == 404) return null;
        if (code != 200) throw new IOException("HTTP " + code);
        InputStream in = c.getInputStream();
        try {
            return parse(new String(readAll(in), UTF8));
        } finally {
            in.close();
        }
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

    /** Downloads the new file into dir and returns it. */
    public static File download(Info info, File dir) throws IOException {
        String link = "https://github.com/" + REPO + "/releases/latest/download/"
            + URLEncoder.encode(info.asset, "UTF-8").replace("+", "%20");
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
                    int r = JOptionPane.showConfirmDialog(null, message(i) + "\n\nDownload it now?",
                        "Update available", JOptionPane.YES_NO_OPTION);
                    if (r == JOptionPane.YES_OPTION) {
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

package com.meernasir.githubmanager.build

/**
 * Auto Update kit. These files are committed to  .github/ghm-autoupdate/  of a repository when its
 * Auto Update option is on (and refreshed when the kit version changes). The build workflow runs inject.py,
 * which adds the update checker to the app for that build only (the repository's own source files are
 * restored right after the build). '§' stands for '$' so Kotlin does not treat it as a string template.
 */
const val KIT_DIR = ".github/ghm-autoupdate"
const val KIT_VERSION = "2"

fun autoUpdateKitFiles(): Map<String, String> = mapOf(
    "VERSION" to KIT_VERSION + "\n",
    "inject.py" to INJECT_PY.replace('§', '$'),
    "GhmProvider.java" to GHM_PROVIDER_JAVA.replace('§', '$'),
    "GhmSettingsActivity.java" to GHM_SETTINGS_JAVA.replace('§', '$')
)

private const val INJECT_PY = """# GitHub Manager Auto Update (kit version 2): runs inside the GitHub Actions build, before the APK is compiled.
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
for f in glob.glob(os.path.join(kit, "*.java")):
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

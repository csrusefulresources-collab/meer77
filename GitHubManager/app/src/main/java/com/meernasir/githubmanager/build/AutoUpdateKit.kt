package com.meernasir.githubmanager.build

/**
 * Auto Update kit. These files are committed once to  .github/ghm-autoupdate/  of a repository when its
 * Auto Update option is on. The build workflow runs inject.py, which adds the update checker to the app
 * for that build only (the repository's own source files are restored right after the build).
 * '§' stands for '$' so Kotlin does not treat it as a string template.
 */
const val KIT_DIR = ".github/ghm-autoupdate"
const val KIT_VERSION = "1"

fun autoUpdateKitFiles(): Map<String, String> = mapOf(
    "VERSION" to KIT_VERSION + "\n",
    "inject.py" to INJECT_PY.replace('§', '$'),
    "GhmProvider.java" to GHM_PROVIDER_JAVA.replace('§', '$')
)

private const val INJECT_PY = """# GitHub Manager Auto Update: runs inside the GitHub Actions build, before the APK is compiled.
# It adds the update checker to the app module for this build only. Your repository files are not changed.
import os
import re
import sys

repo = os.environ.get("GITHUB_REPOSITORY", "")
run = int(os.environ.get("GITHUB_RUN_NUMBER", "1") or 1)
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

# 1. manifest: permissions + provider
mf = os.path.join(main, "AndroidManifest.xml")
t = open(mf, encoding="utf-8").read()
if "com.ghm.autoupdate" not in t:
    perms = ""
    for p in ("android.permission.INTERNET", "android.permission.REQUEST_INSTALL_PACKAGES"):
        if p not in t:
            perms += '\n    <uses-permission android:name="' + p + '" />'
    t = re.sub(r"(<manifest[^>]*>)", lambda m: m.group(1) + perms, t, count=1)
    prov = '\n        <provider android:name="com.ghm.autoupdate.GhmProvider" android:authorities="§{applicationId}.ghm.autoupdate" android:exported="false" android:grantUriPermissions="true" />\n    '
    if "</application>" not in t:
        print("Auto Update: AndroidManifest.xml has no application element")
        sys.exit(1)
    t = t.replace("</application>", prov + "</application>", 1)
    open(mf, "w", encoding="utf-8").write(t)

# 2. the update checker itself
src = open(os.path.join(kit, "GhmProvider.java"), encoding="utf-8").read().replace("__GHM_REPO__", repo)
d = os.path.join(main, "java", "com", "ghm", "autoupdate")
os.makedirs(d, exist_ok=True)
open(os.path.join(d, "GhmProvider.java"), "w", encoding="utf-8").write(src)

# 3. every build must be a higher version than the one before: versionCode = your versionCode + run number
gt = open(gradle, encoding="utf-8").read()
m = re.search(r"(?m)^(\s*versionCode\s*=?\s*)(\d+)", gt)
if m:
    new = int(m.group(2)) + run
    gt = gt[: m.start(2)] + str(new) + gt[m.end(2):]
    open(gradle, "w", encoding="utf-8").write(gt)
    print("Auto Update: versionCode", m.group(2), "->", new)
else:
    print("Auto Update: versionCode is not a plain number in", gradle, "- raise it yourself for every release")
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
import android.database.Cursor;
import android.database.MatrixCursor;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GitHub Manager Auto Update. Added to the app automatically at build time (nothing in your source changes).
 * On start it looks at the latest GitHub Release of this repository; when that release has a higher
 * versionCode it offers the update, downloads the APK and opens the Android installer.
 * It is a ContentProvider so it starts by itself and also serves the downloaded APK to the installer,
 * which means no library and no edit of your own code is needed.
 */
public class GhmProvider extends ContentProvider {
    private static final String REPO = "__GHM_REPO__";
    private static final String PREFS = "ghm_autoupdate";
    private static final String APK_NAME = "update.apk";
    private static final long RECHECK_MS = 6L * 60L * 60L * 1000L;

    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static Application app;
    private static Activity current;
    private static long lastCheck = 0;
    private static boolean working = false;
    private static boolean cancelDownload = false;

    private static long newCode;
    private static String newName = "";
    private static String newNotes = "";
    private static String newUrl = "";
    private static long newSize = 0;

    private static File readyApk;
    private static AlertDialog shown;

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
                } else if (!working && System.currentTimeMillis() - lastCheck > RECHECK_MS) {
                    lastCheck = System.currentTimeMillis();
                    startCheck();
                }
            }
            @Override public void onActivityPaused(Activity activity) {
                if (current == activity) current = null;
            }
            @Override public void onActivityStopped(Activity activity) { }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle b) { }
            @Override public void onActivityDestroyed(Activity activity) {
                if (shown != null && current == null) {
                    try { shown.dismiss(); } catch (Exception ignored) { }
                    shown = null;
                }
            }
        });
    }

    // ------------------------------------------------------------ check

    private static void startCheck() {
        working = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    check();
                } catch (Exception ignored) {
                    // no network or GitHub busy: try again next time
                } finally {
                    working = false;
                }
            }
        }).start();
    }

    private static void check() throws Exception {
        if (app == null || REPO.length() < 3) return;
        String json = httpGet("https://api.github.com/repos/" + REPO + "/releases/latest");
        JSONObject o = new JSONObject(json);
        if (o.optBoolean("draft") || o.optBoolean("prerelease")) return;
        String body = o.optString("body", "");
        Matcher m = Pattern.compile("versionCode:\\s*(\\d+)").matcher(body);
        if (!m.find()) return;
        long code = Long.parseLong(m.group(1));
        PackageInfo pi = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
        long mine = pi.versionCode;
        if (code <= mine) return;
        SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (sp.getLong("skip", -1) == code) return;
        JSONArray assets = o.optJSONArray("assets");
        if (assets == null) return;
        String url = null;
        long size = 0;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (a.optString("name", "").toLowerCase().endsWith(".apk")) {
                url = a.optString("browser_download_url", "");
                size = a.optLong("size", 0);
                break;
            }
        }
        if (url == null || url.length() == 0) return;
        int cut = body.indexOf("\n---");
        String notes = (cut >= 0 ? body.substring(0, cut) : body).trim();
        if (notes.length() > 700) notes = notes.substring(0, 700) + "...";
        newCode = code;
        newName = o.optString("name", o.optString("tag_name", String.valueOf(code)));
        newNotes = notes;
        newUrl = url;
        newSize = size;
        UI.post(new Runnable() {
            @Override public void run() { showOffer(); }
        });
    }

    private static String httpGet(String u) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "GhmAutoUpdate");
        int code = c.getResponseCode();
        if (code != 200) throw new IOException("HTTP " + code);
        InputStream in = c.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    // ------------------------------------------------------------ dialogs

    private static void showOffer() {
        final Activity act = current;
        if (act == null || act.isFinishing()) { lastCheck = 0; return; }
        String msg = "Version " + newName + " is available.";
        if (newNotes.length() > 0) msg += "\n\nWhat's new:\n" + newNotes;
        final long code = newCode;
        shown = new AlertDialog.Builder(act)
            .setTitle("Update available")
            .setMessage(msg)
            .setPositiveButton("Update now", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) { download(act); }
            })
            .setNegativeButton("Later", null)
            .setNeutralButton("Skip this version", new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int w) {
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("skip", code).apply();
                }
            })
            .show();
    }

    private static void download(final Activity act) {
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
        final String url = newUrl;
        final long expected = newSize;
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
                        if (err != null) {
                            if (!"cancelled".equals(err) && app != null) {
                                Toast.makeText(app, "Update failed: " + err, Toast.LENGTH_LONG).show();
                            }
                            lastCheck = 0;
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

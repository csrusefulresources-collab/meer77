# GitHub Manager Auto Update: runs inside the GitHub Actions build, before the APK is compiled.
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
    prov = '\n        <provider android:name="com.ghm.autoupdate.GhmProvider" android:authorities="${applicationId}.ghm.autoupdate" android:exported="false" android:grantUriPermissions="true" />\n    '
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

package com.meernasir.githubmanager.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.meernasir.githubmanager.AppVM
import com.meernasir.githubmanager.data.PickItem
import com.meernasir.githubmanager.data.Screen
import com.meernasir.githubmanager.data.Storage
import com.meernasir.githubmanager.net.ErrorLog
import com.meernasir.githubmanager.net.errText
import com.meernasir.githubmanager.net.fmtSize
import com.meernasir.githubmanager.net.str
import kotlinx.coroutines.delay
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

// ---------------------------------------------------------------- signing

@Composable
fun SigningScreen(vm: AppVM, s: Screen.Signing) {
    val full = s.full
    var statusTitle by remember { mutableStateOf("Checking repository signing setup") }
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(vm.keyTick) {
        val st = vm.secretStatus(full)
        val fresh = vm.prefs.keyVer.isNotEmpty() && vm.prefs.synced[full] == vm.prefs.keyVer
        if (!st.ok) {
            statusTitle = "Setup status unavailable"
            lines = listOf("Could not read status: " + errText(st.res))
        } else {
            statusTitle = when {
                st.missing.isEmpty() && fresh -> "Ready: signing is configured"
                st.missing.isEmpty() -> "Configured, but the key changed. Tap Auto Setup to update"
                else -> "Not configured yet. Tap Auto Setup"
            }
            if (st.missing.isEmpty() && fresh) vm.announce("Signing is configured. Tap Build.")
            lines = com.meernasir.githubmanager.build.SIGN_SECRETS.map { it + ": " + (if (st.present.contains(it)) "Secret (encrypted)" else "Missing") }
        }
    }
    AppScreen(vm, "Signing Key: $full", footer = {
        BarBtn("Auto Setup", {
            vm.act {
                if (vm.configureSigning(full)) { vm.sayA("Signing is ready. Tap Build."); vm.refresh() }
            }
        }, BtnStyle.Primary, "Automatically create the key and configure this repository")
        BarBtn("Build", { vm.startSignedRelease(full, s.branch) }, BtnStyle.Primary, "Build Signed Release APK")
        BarBtn("My Key", { vm.go(Screen.KeyProfile) }, desc = "View or change signing key")
    }) {
        Label(
            if (vm.hasSavedKey()) "Your key: ${vm.prefs.keyAlias} (${File(vm.prefs.keyPath).name})"
            else "No signing key yet. Tap Auto Setup and everything is created for you.", 15, true
        )
        Heading(statusTitle)
        lines.forEach { Label(it, 14) }
        Label("Tap Auto Setup. It creates the key if needed and saves it to this repository as encrypted GitHub secrets. Then tap Build.", 14)
    }
}

@Composable
fun KeyProfileScreen(vm: AppVM) {
    vm.keyTick // re-read when the key changes
    val has = vm.hasSavedKey()
    AppScreen(vm, "My Signing Key", footer = {
        BarBtn(if (has) "New Key" else "Create Key", { vm.createKeyQuick() }, BtnStyle.Primary, "Create a new signing key automatically")
    }) {
        if (has) {
            Heading("Signing key is ready")
            Label("Alias: ${vm.prefs.keyAlias}\nFile: ${vm.prefs.keyPath}", 15)
            Label("This key is used automatically for every repository. You never need to type a password again.", 14)
        } else {
            Heading("No signing key yet")
            Label("Tap Create Key below. The alias, password and certificate are all made automatically. Nothing to type.", 15)
        }
        Heading("More options")
        if (has) {
            FullBtn("Show alias and password", {
                val info = "Alias: ${vm.prefs.keyAlias}\nPassword: ${vm.prefs.keyPass}\nFile: ${vm.prefs.keyPath}"
                vm.dialog = com.meernasir.githubmanager.AppDialog.Info(
                    "Signing key details", info, "Copy", { vm.copyText(info, "Key details") }, "Close", null
                )
            })
            FullBtn("Share key backup file", { vm.shareFile(File(vm.prefs.keyPath), "application/octet-stream") })
            FullBtn("Back up key and password in one file", { vm.backupKeyFlow() }, BtnStyle.Primary, "Share one backup file that holds the key and its password")
        }
        FullBtn("Restore key from a backup file", { vm.restoreKeyBackup() }, desc = "Restore the signing key from a backup file made by this app")
        FullBtn("Create key with my own alias and password", { vm.createKeyCustom() })
        if (has) FullBtn("Change key password", { vm.changePasswordFlow() })
        FullBtn("Use an existing key file (.p12 or .jks)", { vm.importExistingKey() })
        Label("Keystore folder: ${vm.keyDir().absolutePath}", 13)
    }
}

// ---------------------------------------------------------------- settings / about / token

private val USER_GUIDE = """
GitHub Manager User Guide
Created by meerNasir

1. Easy One-Tap Login
- Tap Easy Login on the Login screen and sign in to GitHub.
- The app selects No expiration and only the safe permissions it needs (repo, workflow, delete_repo, read:user, read:org).
- Tap Auto Login. The app generates your token and signs you in automatically.

2. Home Screen
- Use Clear, Sort and Refresh above the repository list. The search box filters while you type.
- Tap a repository to browse files, or tap Menu beside it for pinning, builds, signing, commits, releases, branches, sharing, ZIP download, edit and delete.

3. Attaching Files
- Tap Attach inside any repository folder. Choose Internal Storage, SD Card, or the System file picker.
- Tap files to select them, or tick the checkbox beside a folder to upload the whole folder in one commit. A progress bar shows the upload.

4. Signing Key (fully automatic)
- Tap Build APK, then Build Signed Release APK. If you have no key yet, the app creates one for you with a random strong password.
- The key details are shown once. Tap Copy and continue to keep them. A backup file is in Download > GitHubManager > Keystore.
- Prefer your own password? Open My Signing Key. To use a key you already have, tap Use an existing key file.

5. Signed Release Builds
- The signing data is encrypted on your phone and saved to the repository as GitHub secrets. Nobody can read it back, not even in a public repository.
- If you create a new key later, the next signed build updates every repository automatically.

6. Downloading APKs
- Downloads show a percentage, speed and size. They are checked against the file size and its checksum.
- If the connection drops, the app resumes automatically. You can Pause, and download the same file again later to continue from where it stopped.
- Built APKs are saved in Download > GitHubManager > APK (or the app folder if Android blocks that) and listed in My APKs.

7. Actions, Commits, Releases, Settings
- Actions shows builds, the last 300 log lines, cancel and re-run.
- Commits shows history and changed files. Releases publishes tags and downloads assets.
- Settings has theme, All Files Access, API rate limit, signing key and About.
""".trimIndent()

@Composable
fun SettingsScreen(vm: AppVM) {
    vm.keyTick
    AppScreen(vm, "Settings", footer = {
        BarBtn("Theme", { vm.toggleTheme() }, BtnStyle.Primary, "Switch light or high-contrast dark theme")
        BarBtn("Rate", {
            vm.act {
                val r = vm.api.call("GET", "/rate_limit")
                val rate = r.obj?.obj2("rate")
                if (!r.ok || rate == null) { vm.fail(r); return@act }
                vm.sayA("GitHub API remaining: ${rate.optInt("remaining")} of ${rate.optInt("limit")}")
            }
        }, desc = "Check GitHub API rate limit")
        BarBtn("Token", { vm.go(Screen.Login) }, desc = "Update token or switch account")
        BarBtn("Logout", {
            vm.confirm("Log out", "Remove saved token from this phone?", "Log out") { vm.logout() }
        }, BtnStyle.Danger, "Log out and remove token")
        BarBtn("About", { vm.go(Screen.About) }, desc = "About and User Guide")
    }) {
        Heading("Account and Storage")
        Label("Logged in as: ${vm.user}", 16, true)
        Label("Theme: " + if (vm.dark) "High-Contrast Dark" else "Light", 16)
        Label("Signing Key: " + if (vm.hasSavedKey()) "Ready (${vm.prefs.keyAlias})" else "Not created yet. It is created automatically on first signed build.", 16)
        Label("APK download folder: ${vm.apkDir().absolutePath}", 14)
        FullBtn("My Signing Key", { vm.go(Screen.KeyProfile) }, BtnStyle.Primary)
        if (!Storage.hasAllFilesAccess()) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            FullBtn("Grant All Files Access (for SD Card and Storage)", { Storage.openAllFilesAccess(ctx) }, BtnStyle.Primary)
        }
        FullBtn("Copy APK folder path", { vm.copyText(vm.apkDir().absolutePath, "APK folder path") })
        FullBtn("Check token and view it", { vm.go(Screen.TokenInfo) }, BtnStyle.Primary)
        FullBtn("Built-in token website helper", { vm.go(Screen.WebLogin) })
        FullBtn("Error Log", { vm.go(Screen.ErrorLog) }, desc = "Error Log: record and copy network and GitHub errors")
        Heading("Network")
        CheckRow("If the phone's DNS fails, use a secure DNS backup (recommended)", vm.dnsFallbackOn) { vm.setDnsFallback(it) }
        Label("Fixes \"Unable to resolve host api.github.com\" on phones or networks whose DNS is unreliable.", 14)
        Heading("Updates of GitHub Manager")
        Label("Update source: " + vm.prefs.selfUpdateRepo.ifEmpty { "not set (type the repository of your GitHub Manager, owner/name)" }, 14)
        FullBtn("Set update source", {
            vm.askText("Update source", "owner/name of your GitHub Manager repository", vm.prefs.selfUpdateRepo) { v ->
                vm.prefs.selfUpdateRepo = v.trim().removePrefix("https://github.com/").trim('/')
                vm.sayA(if (vm.prefs.selfUpdateRepo.isEmpty()) "Update source cleared" else "Update source saved: ${vm.prefs.selfUpdateRepo}")
            }
        }, desc = "Set the repository that publishes new versions of this app")
        FullBtn("Check for updates now", { vm.checkSelfUpdate(true) }, BtnStyle.Primary, "Check for a new version of GitHub Manager")
    }
}

@Composable
fun ErrorLogScreen(vm: AppVM) {
    val p = pal()
    val tick = ErrorLog.tick // recompose whenever a new line is written
    val text = remember(tick, vm.errorLogOn) { ErrorLog.fullText() }
    val scroll = rememberScrollState()
    LaunchedEffect(tick) { scroll.scrollTo(scroll.maxValue) }
    AppScreen(vm, "Error Log", scroll = false, footer = {
        BarBtn("Copy", { vm.copyText(ErrorLog.fullText(), "Error log") }, BtnStyle.Primary, "Copy the whole error log with device information")
        BarBtn("Share", { vm.shareText(ErrorLog.fullText(), "Share error log") }, desc = "Share the error log with device information")
        BarBtn("Clear", {
            vm.confirm("Clear error log", "Delete all recorded errors?", "Clear") {
                ErrorLog.clear(); vm.sayA("Error log cleared")
            }
        }, BtnStyle.Danger, "Clear all recorded errors")
    }) {
        CheckRow("Enable Error Logging", vm.errorLogOn) { vm.setErrorLog(it) }
        Label(
            if (vm.errorLogOn) "Recording GitHub API errors, network errors and upload failures. Tap Copy to share the full log."
            else "Logging is off. Turn it on, repeat the action that fails, then come back and tap Copy.", 14
        )
        Box(
            Modifier.weight(1f).fillMaxWidth().background(p.field).padding(8.dp)
        ) {
            SelectionContainer {
                Text(
                    text, color = p.text, fontSize = 12.sp,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    modifier = Modifier.fillMaxSize().verticalScroll(scroll)
                )
            }
        }
    }
}

private fun org.json.JSONObject.obj2(k: String): org.json.JSONObject? = optJSONObject(k)

@Composable
fun AboutScreen(vm: AppVM) {
    AppScreen(vm, "About", footer = {
        BarBtn("Contact Developer", { vm.contactDeveloper() }, BtnStyle.Primary, "Contact Developer")
        BarBtn("Copy Guide", { vm.copyText(USER_GUIDE, "User Guide") }, desc = "Copy User Guide")
    }) {
        Heading("GitHub Manager")
        Label("Created by meerNasir", 17, true)
        Heading("User Guide")
        BigText(USER_GUIDE)
    }
}

@Composable
fun TokenInfoScreen(vm: AppVM) {
    var lines by remember { mutableStateOf(listOf("Checking token, please wait...")) }
    LaunchedEffect(Unit) {
        val out = ArrayList<String>()
        out.add("Token:"); out.add(vm.prefs.token.ifEmpty { "No token saved" }); out.add("")
        val r = vm.api.call("GET", "/user")
        val d = r.obj
        if (r.ok && d != null) {
            out.add("Status: VALID"); out.add("Account: ${d.str("login")}")
            if (d.str("name").isNotEmpty()) out.add("Name: ${d.str("name")}")
            out.add("Account type: ${d.str("type")}")
        } else {
            out.add("Status: NOT VALID"); out.add(errText(r))
        }
        val rl = vm.api.call("GET", "/rate_limit")
        val rate = rl.obj?.obj2("rate")
        if (rl.ok && rate != null) {
            out.add(""); out.add("API calls left: ${rate.optInt("remaining")} of ${rate.optInt("limit")}")
        }
        lines = out
        vm.announce("Token check finished")
    }
    AppScreen(vm, "Token Check", footer = {
        BarBtn("Copy Token", {
            if (vm.prefs.token.isEmpty()) vm.say("No token saved") else vm.copyText(vm.prefs.token, "Token")
        }, BtnStyle.Primary, "Copy token")
        BarBtn("Copy All", { vm.copyText(lines.joinToString("\n"), "Token details") }, desc = "Copy all details")
        BarBtn("Refresh", { vm.replace(Screen.TokenInfo) }, desc = "Check again")
    }) { BigText(lines.joinToString("\n")) }
}

// ---------------------------------------------------------------- web login helper

private fun safeTokenJs(autoSubmit: Boolean): String {
    val head = """
(function(){
var u=location.href||'';
if(/\/(login|session|sessions|sudo|two-factor)/i.test(u)||document.querySelector('input[name="login"],input[name="app_otp"],input[name="sms_otp"]')) return 'NEED_LOGIN';
var note=document.querySelector('#oauth_access_description,input[name="oauth_access[description]"]');
var boxes=document.querySelectorAll('input[type="checkbox"][name*="scope"],input.js-checkbox-scope');
if(!note&&boxes.length===0) return 'OTHER';
if(note&&(!note.value||note.value.trim()==='')){
  var d=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value');
  if(d&&d.set){d.set.call(note,'GitHub Manager App');}else{note.value='GitHub Manager App';}
  note.dispatchEvent(new Event('input',{bubbles:true}));
  note.dispatchEvent(new Event('change',{bubbles:true}));
}
var sels=document.querySelectorAll('select');
for(var i=0;i<sels.length;i++){
  var s=sels[i];
  for(var j=0;j<s.options.length;j++){
    if(/no expiration/i.test(s.options[j].text)||s.options[j].value==='none'){
      if(s.selectedIndex!==j){s.selectedIndex=j;s.dispatchEvent(new Event('change',{bubbles:true}));}
      break;
    }
  }
}
var safe={repo:1,'repo:status':1,repo_deployment:1,public_repo:1,'repo:invite':1,security_events:1,workflow:1,delete_repo:1,'read:user':1,'read:org':1};
for(var pass=0;pass<2;pass++){
  for(var k=0;k<boxes.length;k++){
    var b=boxes[k];
    if(b.disabled) continue;
    var want=!!safe[b.value];
    if(want&&!b.checked){b.click();}
    else if(!want&&b.checked){b.click();}
  }
}
"""
    val submit = """
var gen=null;var bs=document.querySelectorAll('button[type="submit"],input[type="submit"]');
for(var m=0;m<bs.length;m++){if(/generate token/i.test(bs[m].innerText||bs[m].value||'')){gen=bs[m];break;}}
if(gen){gen.disabled=false;setTimeout(function(){gen.click();},250);return 'GENERATED';}
return 'NO_GEN_BTN';
})();
"""
    return head.trimStart() + (if (autoSubmit) submit.trimStart() else "return 'CONFIGURED';\n})();")
}

private const val GRAB_TOKEN_JS = """
(function(){
  var el = document.querySelector('#new-oauth-token');
  if (el && el.textContent && el.textContent.trim()) return el.textContent.trim();
  var copyEl = document.querySelector('[data-clipboard-text^="ghp_"], [data-clipboard-text^="github_pat_"]');
  if (copyEl) return copyEl.getAttribute('data-clipboard-text');
  var m = (document.body && document.body.innerText || '').match(/\b(ghp_[A-Za-z0-9_]{20,}|github_pat_[A-Za-z0-9_]{20,})\b/);
  return m ? m[1] : '';
})();
"""

private suspend fun evalJs(web: WebView, script: String): String = suspendCoroutine { c ->
    try {
        web.evaluateJavascript(script) { c.resume(it ?: "") }
    } catch (e: Exception) {
        c.resume("")
    }
}

private fun unq(raw: String): String = raw.trim().removePrefix("\"").removeSuffix("\"").trim()

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebLoginScreen(vm: AppVM) {
    var web by remember { mutableStateOf<WebView?>(null) }
    var banner by remember { mutableStateOf("Sign in to GitHub if asked, then tap Auto Login below.") }
    var configured by remember { mutableStateOf(false) }
    var autoGrab by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }

    fun setBanner(msg: String, speak: Boolean) {
        if (speak && msg != banner) vm.announce(msg)
        banner = msg
    }

    LaunchedEffect(web) {
        val w = web ?: return@LaunchedEffect
        delay(1600)
        while (!finished) {
            val tok = unq(evalJs(w, GRAB_TOKEN_JS))
            if (tok.startsWith("ghp_") || tok.startsWith("github_pat_")) {
                finished = true
                setBanner("Token detected! Logging in...", true)
                vm.doLogin(tok)
                return@LaunchedEffect
            }
            if (!configured) {
                when (unq(evalJs(w, safeTokenJs(false)))) {
                    "CONFIGURED" -> { configured = true; setBanner("Safe permissions and No expiration selected. Tap Auto Login below.", true) }
                    "NEED_LOGIN" -> setBanner("Please sign in to GitHub on this page.", false)
                }
                delay(1500)
            } else {
                delay(if (autoGrab) 1000 else 1800)
            }
        }
    }

    AppScreen(vm, "Easy GitHub Login", scroll = false, footer = {
        BarBtn("Auto Login", {
            val w = web ?: return@BarBtn
            vm.act {
                val tok = unq(evalJs(w, GRAB_TOKEN_JS))
                if (tok.isNotEmpty() && tok != "null") { finished = true; vm.doLogin(tok); return@act }
                when (unq(evalJs(w, safeTokenJs(true)))) {
                    "GENERATED" -> { autoGrab = true; configured = true; setBanner("Generating token and logging in automatically...", true) }
                    "NEED_LOGIN" -> { setBanner("Sign in to GitHub on this page first, then tap Auto Login.", true); vm.say("Sign in to GitHub first") }
                    else -> {
                        val clip = vm.readClipboard().trim()
                        if (clip.startsWith("ghp_") || clip.startsWith("github_pat_")) { finished = true; vm.doLogin(clip) }
                        else { w.loadUrl(TOKEN_URL); configured = false; setBanner("Opening token creation page...", true) }
                    }
                }
            }
        }, BtnStyle.Primary, "Select safe permissions, set no expiration, generate token, and login automatically")
        BarBtn("Safe Setup", {
            val w = web ?: return@BarBtn
            vm.act {
                if (unq(evalJs(w, safeTokenJs(false))) == "CONFIGURED") {
                    configured = true
                    setBanner("Safe permissions and No expiration selected.", true)
                } else vm.say("Open the token page after signing in first")
            }
        }, desc = "Select safe permissions and No expiration")
        BarBtn("Browser", { vm.openUrl(TOKEN_URL) }, desc = "Open in external browser")
    }) {
        Text(
            banner, color = pal().rowText, fontSize = 14.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth().background(pal().row).padding(12.dp, 8.dp)
        )
        Box(Modifier.fillMaxWidth().weight(1f)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    WebView(c).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        CookieManager.getInstance().setAcceptCookie(true)
                        try { CookieManager.getInstance().setAcceptThirdPartyCookies(this, true) } catch (_: Exception) { }
                        webViewClient = WebViewClient()
                        loadUrl(TOKEN_URL)
                        web = this
                    }
                },
                onRelease = { it.destroy() }
            )
        }
    }
}

// ---------------------------------------------------------------- local storage picker

private class Sel(val abs: String, val name: String)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PickerScreen(vm: AppVM, s: Screen.Picker) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var path by remember { mutableStateOf(s.root) }
    var tick by remember { mutableStateOf(0) }
    var filter by remember { mutableStateOf("") }
    val files = remember { mutableStateListOf<Sel>() }
    val dirs = remember { mutableStateListOf<Sel>() }

    val sortNames = listOf("A to Z", "Z to A", "Newest first", "Oldest first", "Largest first", "Smallest first")
    var sortMode by remember { mutableStateOf(vm.prefs.pickerSort.coerceIn(0, 5)) }
    val pins = remember { mutableStateListOf<String>().also { it.addAll(vm.prefs.pinnedFolders) } }
    val sizes = remember(path, tick) { mutableStateMapOf<String, Long>() }
    var focusTarget by remember { mutableStateOf<String?>(null) }
    val topReq = remember { BringIntoViewRequester() }
    fun savePins() { vm.prefs.pinnedFolders = pins.toSet() }

    // folder sizes are counted in the background, only when you sort by size
    LaunchedEffect(path, tick, sortMode) {
        if (sortMode == 4 || sortMode == 5) {
            val dirList = withContext(Dispatchers.IO) { File(path).listFiles()?.filter { it.isDirectory } ?: emptyList() }
            for (d in dirList) {
                if (sizes[d.absolutePath] == null) sizes[d.absolutePath] = withContext(Dispatchers.IO) { folderBytes(d) }
            }
        }
    }

    val isKey = { n: String -> val l = n.lowercase(); l.endsWith(".jks") || l.endsWith(".keystore") || l.endsWith(".p12") || l.endsWith(".pfx") }
    val items = remember(path, tick, sortMode, pins.toList(), sizes.size) {
        fun sz(f: File): Long = if (f.isFile) f.length() else (sizes[f.absolutePath] ?: 0L)
        Storage.listSorted(File(path)).sortedWith(Comparator { a, b ->
            if (a.isDirectory != b.isDirectory) return@Comparator if (a.isDirectory) -1 else 1
            if (a.isDirectory) {
                val pa = pins.contains(a.absolutePath)
                val pb = pins.contains(b.absolutePath)
                if (pa != pb) return@Comparator if (pa) -1 else 1
            }
            if (!s.multi) {
                val ka = isKey(a.name); val kb = isKey(b.name)
                if (ka != kb) return@Comparator if (ka) -1 else 1
            }
            val byName = a.name.lowercase().compareTo(b.name.lowercase())
            val r = when (sortMode) {
                1 -> b.name.lowercase().compareTo(a.name.lowercase())
                2 -> b.lastModified().compareTo(a.lastModified())
                3 -> a.lastModified().compareTo(b.lastModified())
                4 -> sz(b).compareTo(sz(a))
                5 -> sz(a).compareTo(sz(b))
                else -> byName
            }
            if (r != 0) r else byName
        })
    }
    fun goUp() {
        val parent = File(path).parentFile
        if (path != s.root && parent != null) {
            focusTarget = path // after going back, focus stays on the folder we came out of
            path = parent.absolutePath
        } else {
            vm.onBack()
        }
    }
    fun openSortMenu() {
        val labels = sortNames.mapIndexed { i, n -> if (i == sortMode) "$n (current)" else n }
        vm.chooser("Sort by", labels) { i ->
            sortMode = i - 1
            vm.prefs.pickerSort = sortMode
            vm.announce("Sorted: ${sortNames[sortMode]}")
        }
    }
    fun folderMenu(abs: String, name: String) {
        val pinned = pins.contains(abs)
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (s.multi) {
            val selected = dirs.any { it.abs == abs }
            labels.add(if (selected) "Unselect folder" else "Select folder")
            acts.add {
                dirs.removeAll { it.abs == abs }
                if (!selected) dirs.add(Sel(abs, name))
                vm.announce(if (!selected) "Folder selected: $name" else "Folder unselected: $name")
            }
        }
        labels.add(if (pinned) "Unpin folder" else "Pin folder (shown first next time)")
        acts.add {
            if (pinned) pins.remove(abs) else pins.add(abs)
            savePins()
            vm.announce(if (pinned) "Unpinned $name" else "Pinned $name. It is shown first next time")
        }
        labels.add("Open folder")
        acts.add { path = abs }
        vm.chooser("Folder: $name", labels) { i -> acts[i - 1]() }
    }
    val dateFmt = remember { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US) }
    fun extra(f: File): String = when (sortMode) {
        2, 3 -> ", " + dateFmt.format(java.util.Date(f.lastModified()))
        4, 5 -> if (f.isDirectory) (sizes[f.absolutePath]?.let { ", " + fmtSize(it) } ?: "") else ""
        else -> ""
    }
    BackHandler(enabled = path != s.root) { goUp() }

    val title = if (path == s.root) s.rootTitle else File(path).name
    val total = files.size + dirs.size

    AppScreen(
        vm, (if (s.multi) "" else "Pick Keystore: ") + title, noBack = true,
        footer = {
            BarBtn("Back", { goUp() }, desc = "Go back")
            if (s.multi) {
                BarBtn("Clear", { files.clear(); dirs.clear(); vm.announce("Selection cleared") }, desc = "Clear all selections")
                BarBtn("Select All", {
                    var added = 0
                    for (f in items) if (f.isFile && files.none { it.abs == f.absolutePath }) { files.add(Sel(f.absolutePath, f.name)); added++ }
                    vm.announce("$added files selected")
                }, desc = "Select all files in this folder")
                BarBtn(if (total > 0) "Upload ($total)" else "Upload", {
                    if (total == 0) { vm.say("Select at least one file or folder first"); return@BarBtn }
                    val list = ArrayList<PickItem>()
                    val used = HashSet<String>()
                    fun unique(abs: String, rel: String): String {
                        if (used.add(rel)) return rel
                        val parent = File(abs).parentFile?.name ?: ""
                        val alt = if (parent.isNotEmpty()) "$parent/$rel" else rel
                        if (used.add(alt)) return alt
                        var i = 2
                        while (used.contains("${i}_$rel")) i++
                        used.add("${i}_$rel"); return "${i}_$rel"
                    }
                    for (f in files) list.add(PickItem(f.abs, unique(f.abs, f.name)))
                    for (d in dirs) {
                        val before = list.size
                        collectFolder(File(d.abs), d.name, list)
                        if (list.size == before) vm.say("Empty folder skipped: ${d.name}")
                        if (list.size >= 1000) { vm.say("Limit reached: only first 1000 files included."); break }
                    }
                    if (list.isEmpty()) { vm.say("Nothing to upload"); return@BarBtn }
                    s.onMulti?.invoke(list)
                }, BtnStyle.Primary, "Upload ${files.size} files and ${dirs.size} folders")
            }
        }
    ) {
        Box(Modifier.bringIntoViewRequester(topReq)) { Label("Path: $path", 13) }
        LaunchedEffect(path) {
            if (focusTarget == null) {
                topReq.bringIntoView()
            } else {
                delay(700)
                focusTarget = null // the folder was not in this list (filtered out): forget it
            }
        }
        if (items.isEmpty() && !Storage.hasAllFilesAccess()) {
            FullBtn("Grant All Files Access permission", { Storage.openAllFilesAccess(ctx); vm.say("Enable All files access, then tap Refresh") }, BtnStyle.Primary)
        }
        Field("Filter items in this folder", filter, { filter = it })
        ButtonRow { BarBtn("Refresh", { tick++ }, desc = "Refresh folder") }
        val q = filter.trim().lowercase()
        val shown = items.filter { q.isEmpty() || it.name.lowercase().contains(q) }
        // the first thing in the list: Sort by
        FullBtn(
            "Sort by: ${sortNames[sortMode]}", { openSortMenu() }, BtnStyle.Primary,
            "Sort by. Now ${sortNames[sortMode]}. Tap to choose A to Z, Z to A, Newest first, Oldest first, Largest first or Smallest first"
        )
        if ((sortMode == 4 || sortMode == 5) && items.any { it.isDirectory && sizes[it.absolutePath] == null }) {
            Label("Counting folder sizes...", 13)
        }
        if (path == s.root) {
            val pinnedHere = pins.filter { it.startsWith(s.root) && File(it).isDirectory }.sortedBy { it.lowercase() }
            if (pinnedHere.isNotEmpty()) {
                Heading("Pinned folders")
                for (abs in pinnedHere) {
                    key("pin" + abs) {
                        val f = File(abs)
                        AppButton(
                            "Pinned folder, ${f.name}, in ${f.parent ?: ""}", { path = abs },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), style = BtnStyle.Row,
                            onLong = { folderMenu(abs, f.name) }
                        )
                    }
                }
            }
        }
        Heading("${shown.size} items")
        if (shown.isEmpty()) Label("No items found in this folder.", 15)
        for (f in shown) {
            val abs = f.absolutePath
            val name = f.name
            if (f.isDirectory) {
                key(abs) {
                    val fr = remember { FocusRequester() }
                    val brv = remember { BringIntoViewRequester() }
                    val pinned = pins.contains(abs)
                    val prefix = if (pinned) "Pinned folder, " else "Folder, "
                    LaunchedEffect(focusTarget) {
                        if (focusTarget == abs) {
                            delay(120)
                            try { brv.bringIntoView() } catch (_: Exception) { }
                            try { fr.requestFocus() } catch (_: Exception) { }
                            vm.announce("Back. Focus is on folder $name")
                            focusTarget = null
                        }
                    }
                    if (s.multi) {
                        val selected = dirs.any { it.abs == abs }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            AppButton(
                                (if (selected) "Selected folder, " else prefix) + name + extra(f), { path = abs },
                                modifier = Modifier.padding(vertical = 4.dp).weight(1f).focusRequester(fr).bringIntoViewRequester(brv),
                                style = BtnStyle.Row, onLong = { folderMenu(abs, name) },
                                desc = (if (selected) "Selected folder, " else prefix) + name + extra(f) + ". Long press for Select and Pin options"
                            )
                            Checkbox(
                                checked = selected,
                                onCheckedChange = { on ->
                                    dirs.removeAll { it.abs == abs }
                                    if (on) dirs.add(Sel(abs, name))
                                    vm.announce(if (on) "Folder selected: $name" else "Folder unselected: $name")
                                },
                                modifier = Modifier.semantics { contentDescription = "Select folder $name for upload" }
                            )
                        }
                    } else {
                        AppButton(
                            prefix + name + extra(f), { path = abs },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).focusRequester(fr).bringIntoViewRequester(brv),
                            style = BtnStyle.Row, onLong = { folderMenu(abs, name) },
                            desc = prefix + name + extra(f) + ". Long press for Pin options"
                        )
                    }
                }
            } else if (s.multi) {
                val selected = files.any { it.abs == abs }
                RowBtn((if (selected) "Selected, " else "") + "$name, ${fmtSize(f.length())}" + extra(f), {
                    if (selected) files.removeAll { it.abs == abs } else files.add(Sel(abs, name))
                    vm.announce((if (!selected) "Selected " else "Unselected ") + name)
                })
            } else {
                RowBtn("$name, ${fmtSize(f.length())}" + extra(f), {
                    vm.onBack()
                    s.onSingle?.invoke(abs, name)
                })
            }
        }
    }
}

/** Total size of a folder, counted up to 20000 files so a huge folder cannot make the list wait. */
private fun folderBytes(dir: File): Long {
    var total = 0L
    var seen = 0
    val stack = ArrayDeque<File>()
    stack.add(dir)
    while (stack.isNotEmpty() && seen < 20000) {
        val d = stack.removeLast()
        val list = try { d.listFiles() } catch (_: Exception) { null } ?: continue
        for (f in list) {
            if (f.isDirectory) stack.add(f) else { total += f.length(); seen++ }
        }
    }
    return total
}

private fun collectFolder(dir: File, rel: String, out: MutableList<PickItem>) {
    for (f in Storage.listSorted(dir)) {
        if (out.size >= 1000) return
        if (f.isDirectory) collectFolder(f, rel + "/" + f.name, out)
        else out.add(PickItem(f.absolutePath, rel + "/" + f.name))
    }
}

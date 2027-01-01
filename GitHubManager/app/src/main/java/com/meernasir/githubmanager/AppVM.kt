package com.meernasir.githubmanager

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.meernasir.githubmanager.build.SIGN_SECRETS
import com.meernasir.githubmanager.build.KIT_DIR
import com.meernasir.githubmanager.build.KIT_VERSION
import com.meernasir.githubmanager.build.WF
import com.meernasir.githubmanager.build.WF_RELEASE
import com.meernasir.githubmanager.build.WF_UNZIP
import com.meernasir.githubmanager.build.buildUnzipYaml
import com.meernasir.githubmanager.build.buildReleaseYaml
import com.meernasir.githubmanager.build.autoUpdateKitFiles
import com.meernasir.githubmanager.build.luaUpdateBlock
import com.meernasir.githubmanager.build.withLuaUpdateBlock
import com.meernasir.githubmanager.build.YamlOpts
import com.meernasir.githubmanager.build.buildYaml
import com.meernasir.githubmanager.build.detectProject
import com.meernasir.githubmanager.data.ApkOrigin
import com.meernasir.githubmanager.data.Prefs
import com.meernasir.githubmanager.data.Repo
import com.meernasir.githubmanager.data.Screen
import com.meernasir.githubmanager.data.Storage
import com.meernasir.githubmanager.data.UploadFile
import com.meernasir.githubmanager.net.API
import com.meernasir.githubmanager.net.ApiResult
import com.meernasir.githubmanager.net.DlResult
import com.meernasir.githubmanager.net.DownloadRequest
import com.meernasir.githubmanager.net.ErrorLog
import com.meernasir.githubmanager.net.FallbackDns
import com.meernasir.githubmanager.net.LargeFiles
import com.meernasir.githubmanager.net.RetryPolicy
import com.meernasir.githubmanager.net.isTransient
import com.meernasir.githubmanager.net.Downloader
import com.meernasir.githubmanager.net.GitHubApi
import com.meernasir.githubmanager.net.Progress
import com.meernasir.githubmanager.net.arr
import com.meernasir.githubmanager.net.encPath
import com.meernasir.githubmanager.net.errText
import com.meernasir.githubmanager.net.fmtSize
import com.meernasir.githubmanager.net.jobj
import com.meernasir.githubmanager.net.obj
import com.meernasir.githubmanager.net.objects
import com.meernasir.githubmanager.net.safeName
import com.meernasir.githubmanager.net.str
import com.meernasir.githubmanager.net.urlenc
import com.meernasir.githubmanager.signing.KeyTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** Files above this size are offered Release asset / Git LFS (GitHub refuses repository requests of about 100 MB). */
private const val BIG_FILE_BYTES = 60L * 1024 * 1024
private const val REPO_MAX_BYTES = 100L * 1024 * 1024

sealed class AppDialog {
    class Chooser(val title: String, val labels: List<String>, val onPick: (Int) -> Unit) : AppDialog()
    class Confirm(val title: String, val message: String, val yes: String, val onYes: () -> Unit) : AppDialog()
    class Ask(val title: String, val hint: String, val value: String, val isPass: Boolean, val onOk: (String) -> Unit) : AppDialog()
    class Info(
        val title: String,
        val message: String,
        val positive: String,
        val onPositive: () -> Unit,
        val negative: String? = null,
        val onNegative: (() -> Unit)? = null,
        val cancelable: Boolean = true
    ) : AppDialog()
}

class Busy(
    val message: String,
    val progress: Float? = null,
    val detail: String = "",
    val stopLabel: String = "Hide",
    val onStop: (() -> Unit)? = null,
    val extraLabel: String? = null,
    val onExtra: (() -> Unit)? = null
) {
    fun with(message: String, progress: Float? = null, detail: String = "") =
        Busy(message, progress, detail, stopLabel, onStop, extraLabel, onExtra)
}

object A11y {
    @Volatile var view: View? = null
}

class AppVM(app: Application) : AndroidViewModel(app) {
    private val ctx: Context get() = getApplication<Application>().applicationContext
    val prefs = Prefs(app)
    val api = GitHubApi { prefs.token }
    private val largeFiles = LargeFiles(api) { prefs.token }
    private val downloader = Downloader(api.downloadClient) { prefs.token }
    private val main = Handler(Looper.getMainLooper())

    // ---------------- observable state ----------------
    var dark by mutableStateOf(prefs.dark)
    var user by mutableStateOf(prefs.user)
    var sort by mutableStateOf(prefs.sort)
    var pins by mutableStateOf(prefs.pins)
    var repos by mutableStateOf<List<Repo>?>(null)
    var query by mutableStateOf("")
    var dialog by mutableStateOf<AppDialog?>(null)
    var busy by mutableStateOf<Busy?>(null)
    var keyTick by mutableStateOf(0)

    class Entry(val id: Long, val screen: Screen)

    private var nextId = 1L
    val stack = mutableStateListOf<Entry>()

    var errorLogOn by mutableStateOf(prefs.errorLog)
    var dnsFallbackOn by mutableStateOf(prefs.dnsFallback)

    fun setDnsFallback(on: Boolean) {
        prefs.dnsFallback = on
        dnsFallbackOn = on
        FallbackDns.enabled = on
        announce(if (on) "Secure DNS backup on" else "Secure DNS backup off")
    }

    /** Screens that only list things from GitHub: safe to reload by themselves when the connection comes back. */
    private fun isListScreen(s: Screen?): Boolean = s is Screen.Home || s is Screen.Files || s is Screen.Commits ||
        s is Screen.Releases || s is Screen.Branches || s is Screen.Collabs || s is Screen.Actions || s is Screen.ViewFile

    /**
     * When the connection returns after a failed load ("Unable to resolve host" and similar), the screen that
     * could not load is reloaded by itself, so you do not have to go back and open it again.
     */
    private fun watchConnection() {
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    viewModelScope.launch {
                        val recent = System.currentTimeMillis() - api.lastNetworkFailureAt < 5 * 60_000L
                        if (recent && busy == null && dialog == null && isListScreen(stack.lastOrNull()?.screen)) {
                            delay(1500)
                            if (busy == null && dialog == null && isListScreen(stack.lastOrNull()?.screen)) {
                                api.lastNetworkFailureAt = 0L
                                announce("Connection is back. Reloading.")
                                refresh()
                            }
                        }
                    }
                }
            })
        } catch (_: Exception) {
        }
    }

    init {
        ErrorLog.init(app, prefs.errorLog)
        FallbackDns.enabled = prefs.dnsFallback
        watchConnection()
        api.networkWaiter = { waitForInternet() }
        downloader.networkWaiter = { waitForInternet() }
        go(if (prefs.token.isNotEmpty()) Screen.Home else Screen.Login)
        scheduleSelfUpdateCheck()
    }

    /** Checks once for a newer GitHub Manager a few seconds after the app opens (when an update source is set). */
    private fun scheduleSelfUpdateCheck() {
        viewModelScope.launch {
            delay(5000)
            checkSelfUpdate(false)
        }
    }

    fun setErrorLog(on: Boolean) {
        prefs.errorLog = on
        errorLogOn = on
        if (on) {
            ErrorLog.enabled = true
            ErrorLog.log("LOG STARTED", "", null, "Error logging enabled")
        } else {
            ErrorLog.log("LOG STOPPED", "", null, "Error logging disabled")
            ErrorLog.enabled = false
        }
        announce(if (on) "Error logging on" else "Error logging off")
    }

    // ---------------- messages ----------------
    fun say(msg: String) {
        main.post { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show() }
    }

    fun announce(msg: String) {
        main.post { try { A11y.view?.announceForAccessibility(msg) } catch (_: Exception) { } }
    }

    fun sayA(msg: String) { say(msg); announce(msg) }

    fun fail(r: ApiResult) { sayA(errText(r)) }

    // ---------------- navigation ----------------
    fun go(s: Screen) { stack.add(Entry(nextId++, s)) }

    fun replace(s: Screen) {
        if (stack.isEmpty()) go(s) else stack[stack.size - 1] = Entry(nextId++, s)
    }

    fun refresh() { stack.lastOrNull()?.let { replace(it.screen) } }

    fun popReplace(s: Screen) {
        if (stack.size > 1) stack.removeAt(stack.size - 1)
        replace(s)
    }

    fun popTo(depth: Int) { while (stack.size > depth && stack.size > 1) stack.removeAt(stack.size - 1) }

    fun goHome() { stack.clear(); go(Screen.Home) }

    /** Returns false when there is nothing left to go back to (the activity should close). */
    fun onBack(): Boolean {
        if (busy != null) { busy = null; return true }
        if (dialog != null) { dialog = null; return true }
        if (stack.size > 1) { stack.removeAt(stack.size - 1); return true }
        return false
    }

    // ---------------- dialogs / busy ----------------
    fun chooser(title: String, labels: List<String>, onPick: (Int) -> Unit) { dialog = AppDialog.Chooser(title, labels, onPick) }

    fun confirm(title: String, msg: String, yes: String = "Yes", onYes: () -> Unit) { dialog = AppDialog.Confirm(title, msg, yes, onYes) }

    fun askText(title: String, hint: String, value: String = "", isPass: Boolean = false, onOk: (String) -> Unit) {
        dialog = AppDialog.Ask(title, hint, value, isPass, onOk)
    }

    private suspend fun askYesNo(title: String, msg: String, yes: String): Boolean = suspendCoroutine { cont ->
        dialog = AppDialog.Info(title, msg, yes, { cont.resume(true) }, "Cancel", { cont.resume(false) }, cancelable = false)
    }

    fun busyShow(msg: String, stopLabel: String = "Hide", onStop: (() -> Unit)? = null) {
        busy = Busy(msg, null, "", stopLabel, onStop)
        announce(msg)
    }

    fun busyText(msg: String) {
        val b = busy ?: return
        busy = b.with(msg)
        if (msg != b.message) announce(msg)
        fgTitle?.let { DownloadService.progress(ctx, it, -1, msg) }
    }

    /** Set while a build or release is running, so the progress notification shows the same text as the screen. */
    private var fgTitle: String? = null

    private suspend fun withForeground(title: String, block: suspend () -> Unit) {
        DownloadService.start(ctx, title)
        fgTitle = title
        try {
            block()
        } finally {
            fgTitle = null
            DownloadService.stop(ctx)
        }
    }

    fun busyProgress(msg: String, progress: Float, detail: String = "") {
        val b = busy ?: return
        busy = b.with(msg, progress, detail)
    }

    fun busyEnd() { busy = null }

    /** Runs [block] in the app scope (survives screen changes) and shows any unexpected error. */
    fun act(block: suspend CoroutineScope.() -> Unit): Job = viewModelScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            busy = null
            throw e
        } catch (e: Throwable) {
            busy = null
            ErrorLog.logException("UNEXPECTED ERROR", "app action", e)
            say("Error: ${e.message ?: e}")
        }
    }

    // ---------------- clipboard / links ----------------
    fun copyText(text: String, what: String = "Text") {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("text", text))
            sayA("$what copied")
        } catch (e: Exception) {
            say("Copy failed")
        }
    }

    fun readClipboard(): String = try {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (cm.hasPrimaryClip()) cm.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: "" else ""
    } catch (_: Exception) {
        ""
    }

    fun openUrl(url: String) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            say("Cannot open browser")
        }
    }

    fun contactDeveloper() {
        val url = "https://wa.me/923411188190"
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
            }
        }
        openUrl(url)
    }

    // ---------------- files: install / share ----------------
    fun installApk(f: File) {
        if (!Storage.canInstallApks(ctx)) {
            dialog = AppDialog.Info(
                "Allow installing apps",
                "Android needs your permission to install the APK. Tap Open settings, switch on \"Allow from this source\", then come back and install again.",
                "Open settings", { Storage.openInstallPermissionSettings(ctx) }, "Cancel", null
            )
            return
        }
        try {
            val i = Intent(Intent.ACTION_VIEW)
            i.setDataAndType(Storage.fileUri(ctx, f), "application/vnd.android.package-archive")
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(i)
        } catch (e: Exception) {
            say("Cannot start installer. Open the file from your file manager: ${f.absolutePath}")
        }
    }

    fun shareFile(f: File, mime: String = "application/vnd.android.package-archive") {
        try {
            val i = Intent(Intent.ACTION_SEND)
            i.type = mime
            i.putExtra(Intent.EXTRA_STREAM, Storage.fileUri(ctx, f))
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val c = Intent.createChooser(i, "Share file")
            c.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(c)
        } catch (e: Exception) {
            say("Cannot share file")
        }
    }

    fun apkDir() = Storage.apkDir(ctx)
    fun downloadDir() = Storage.downloadDir(ctx)
    fun keyDir() = Storage.keyDir(ctx)

    // ---------------- download with progress / resume / verify ----------------
    /** Returns the saved file, or null when failed, paused or cancelled (messages are shown here). */
    suspend fun runDownload(req: DownloadRequest): File? {
        ErrorLog.feature = "Download"
        val title = "Downloading ${req.label}"
        var mode = 0 // 1 = pause, 2 = cancel
        var lastAnnounced = -1
        var lastNotified = -1
        var lastPct = 0
        var active = true
        DownloadService.start(ctx, title)
        try {
            return coroutineScope {
                val d = async {
                    downloader.download(req) { p: Progress ->
                        if (active) {
                            val pct = if (p.total > 0) (p.done * 100 / p.total).toInt().coerceIn(0, 100) else -1
                            if (pct >= 0) lastPct = pct
                            val sizeText = if (p.total > 0) "${fmtSize(p.done)} of ${fmtSize(p.total)}" else fmtSize(p.done)
                            val left = if (p.speedBps > 0 && p.total > p.done) (p.total - p.done) / p.speedBps else -1L
                            val eta = if (left >= 0) ", " + (if (left >= 3600) "${left / 3600} h ${(left % 3600) / 60} min" else if (left >= 60) "${left / 60} min ${left % 60} s" else "$left s") + " left" else ""
                            val speedText = if (p.speedBps > 0) ", ${fmtSize(p.speedBps)}/s$eta" else ""
                            val detail = (sizeText + speedText + (if (p.note.isNotEmpty()) "\n${p.note}" else "")).trim()
                            val cur = busy
                            if (cur != null) {
                                busy = cur.with(title, if (pct >= 0) pct / 100f else null, detail)
                            }
                            if (pct >= 0 && pct != lastNotified) {
                                lastNotified = pct
                                DownloadService.progress(ctx, title, pct, "$pct%  $sizeText")
                            }
                            if (pct >= 0 && pct / 10 != lastAnnounced) {
                                lastAnnounced = pct / 10
                                announce("Downloading $pct percent")
                            }
                        }
                    }
                }
                busy = Busy(
                    title, 0f, "Starting...", "Pause",
                    onStop = { mode = 1; d.cancel() },
                    extraLabel = "Cancel",
                    onExtra = { mode = 2; d.cancel() }
                )
                announce(title)
                val res: DlResult? = try {
                    d.await()
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                }
                active = false
                busy = null
                when (res) {
                    is DlResult.Ok -> {
                        req.origin?.let { prefs.setApkOrigin(res.file.name, it) }
                        res.file
                    }
                    is DlResult.Fail -> {
                        ErrorLog.log("DOWNLOAD FAILED", req.label, res.code, res.message)
                        sayA(res.message); null
                    }
                    null -> {
                        if (mode == 2) {
                            downloader.discardPartial(req.dest)
                            sayA("Download cancelled")
                        } else {
                            sayA("Download paused at $lastPct percent. Tap download again to continue from where it stopped.")
                        }
                        null
                    }
                }
            }
        } finally {
            active = false
            DownloadService.stop(ctx)
        }
    }

    fun downloadFile(req: DownloadRequest, install: Boolean) {
        act {
            val f = runDownload(req) ?: return@act
            if (install && f.name.lowercase().endsWith(".apk")) {
                sayA("Saved and verified: ${f.absolutePath}")
                installApk(f)
            } else {
                sayA("Saved to ${f.absolutePath}")
            }
        }
    }

    /** Download a file of a repository through the contents API (raw), verified with its git SHA. */
    fun downloadRepoFile(full: String, branch: String, path: String, size: Long, sha: String?, dest: File, install: Boolean) {
        downloadFile(
            DownloadRequest(
                url = "$API/repos/$full/contents/${encPath(path)}?ref=${urlenc(branch)}",
                dest = dest, label = path.substringAfterLast("/"),
                accept = "application/vnd.github.raw",
                expectedSize = size, gitSha = sha, identity = sha,
                altUrl = "https://raw.githubusercontent.com/$full/${urlenc(branch)}/${encPath(path)}",
                origin = if (path.lowercase().endsWith(".apk")) ApkOrigin("repo", full, branch, path, 0, path.substringAfterLast("/")) else null
            ),
            install
        )
    }

    // ---------------- login / settings ----------------
    fun doLogin(tok: String) {
        act {
            val old = prefs.token
            prefs.token = tok
            busyShow("Please wait")
            val r = api.call("GET", "/user")
            busyEnd()
            val o = r.obj
            if (!r.ok || o == null) {
                prefs.token = old
                fail(r)
                return@act
            }
            val login = o.str("login")
            prefs.user = login
            user = login
            repos = null
            sayA("Logged in as $login")
            goHome()
        }
    }

    fun logout() {
        prefs.clearLogin()
        user = ""
        repos = null
        stack.clear()
        go(Screen.Login)
    }

    fun toggleTheme() {
        dark = !dark
        prefs.dark = dark
        announce(if (dark) "High-Contrast Dark theme enabled" else "Light theme enabled")
    }

    fun toggleSort() {
        sort = if (sort == "name") "pushed" else "name"
        prefs.sort = sort
        announce(if (sort == "name") "Sorted by name" else "Sorted by recently updated")
    }

    fun isPinned(full: String) = pins.contains(full)

    fun togglePin(full: String) {
        val s = HashSet(pins)
        if (!s.add(full)) s.remove(full)
        pins = s
        prefs.pins = s
    }

    // ---------------- repositories ----------------
    suspend fun loadReposNow(): Boolean {
        busyShow("Loading repositories")
        val all = ArrayList<Repo>()
        var page = 1
        while (page <= 10) {
            val r = api.call("GET", "/user/repos?per_page=100&sort=pushed&page=$page")
            val arr = r.arr
            if (!r.ok || arr == null) {
                busyEnd(); fail(r); return false
            }
            arr.objects().forEach { all.add(Repo(it)) }
            if (arr.length() >= 100) busyText("Loading repositories, ${all.size} loaded") else break
            page++
        }
        busyEnd()
        repos = all
        return true
    }

    fun reloadRepos(then: (() -> Unit)? = null) { act { repos = null; if (loadReposNow()) then?.invoke() } }

    fun pickRepo(title: String, onPick: (Repo) -> Unit) {
        act {
            if (repos == null && !loadReposNow()) return@act
            val list = repos ?: emptyList()
            if (list.isEmpty()) { say("You have no repositories yet. Create one first."); return@act }
            chooser(title, list.map { it.fullName }) { i -> onPick(list[i - 1]) }
        }
    }

    fun repoLine(r: Repo): String =
        (if (isPinned(r.fullName)) "Pinned, " else "") + r.fullName + (if (r.isPrivate) ", Private" else ", Public") +
            (if (r.archived) ", Archived" else "") + ", updated " + r.pushedAt.take(10)

    fun deleteRepo(r: Repo) {
        confirm("Delete repository", "Permanently delete ${r.fullName} and all its files?", "Delete") {
            askText("Type repository name to confirm", r.name) { v ->
                if (v.trim() != r.name) { say("Name did not match. Nothing deleted."); return@askText }
                act {
                    busyShow("Please wait")
                    val res = api.call("DELETE", "/repos/${r.fullName}")
                    busyEnd()
                    if (!res.ok) { fail(res); return@act }
                    repos = null
                    say("Repository deleted")
                    goHome()
                }
            }
        }
    }

    fun repoMenu(r: Repo) {
        val branch = r.defaultBranch
        val full = r.fullName
        chooser(
            full,
            listOf(
                "Open files", if (isPinned(full)) "Unpin from top" else "Pin to top", "Build APK (Signed or Debug)",
                "Signing Key Setup for this repo", "Commits history", "Releases", "Branches", "Permissions and sharing",
                "Share quickly with username (Write)", "Edit name, description, visibility", "Copy repository URL",
                "Download repository ZIP", "Open on GitHub website", "Delete repository"
            )
        ) { i ->
            when (i) {
                1 -> go(Screen.Files(full, branch, ""))
                2 -> { togglePin(full); say(if (isPinned(full)) "Pinned to top" else "Unpinned") }
                3 -> promptBuild(full, branch)
                4 -> go(Screen.Signing(full, branch))
                5 -> go(Screen.Commits(full, branch))
                6 -> go(Screen.Releases(full, branch))
                7 -> go(Screen.Branches(full, branch))
                8 -> go(Screen.Collabs(full))
                9 -> addCollab(full, null, true)
                10 -> go(Screen.EditRepo(r))
                11 -> copyText("https://github.com/$full", "Repository URL")
                12 -> downloadZip(full, branch)
                13 -> openUrl("https://github.com/$full")
                else -> deleteRepo(r)
            }
        }
    }

    fun downloadZip(full: String, branch: String) {
        val dest = File(downloadDir(), safeName(full) + "_" + safeName(branch) + ".zip")
        downloadFile(DownloadRequest("$API/repos/$full/zipball/${urlenc(branch)}", dest, dest.name), false)
    }

    fun addCollab(full: String, after: (() -> Unit)?, auto: Boolean) {
        askText("Share with GitHub username", "Exact GitHub username, not email") { raw ->
            var u = raw.trim()
            u = u.replace(Regex("^https?://github\\.com/"), "").replace(Regex("^github\\.com/"), "").removePrefix("@")
            u = u.replace(Regex("[/?#].*$"), "").trim()
            if (u.isEmpty()) return@askText
            if (u.equals(user, ignoreCase = true)) { say("This is your own account. Enter another user's GitHub username."); return@askText }
            val perms = listOf("pull", "triage", "push", "maintain", "admin")
            act {
                busyShow("Please wait")
                val ur = api.call("GET", "/users/${urlenc(u)}")
                busyEnd()
                if (!ur.ok) {
                    if (ur.code == 404) say("No GitHub user named $u. Check the exact username.") else fail(ur)
                    return@act
                }
                ur.obj?.str("login")?.takeIf { it.isNotEmpty() }?.let { u = it }
                val grant = { p: String ->
                    act {
                        busyShow("Please wait")
                        val r = api.call("PUT", "/repos/$full/collaborators/${urlenc(u)}", jobj("permission" to p))
                        busyEnd()
                        if (!r.ok) {
                            if (r.code == 404 || r.code == 403) say("GitHub refused permission (${r.code}). Only repository owners or admins can share.") else fail(r)
                        } else {
                            say(if (r.code == 201) "Invitation sent to $u. They can edit after accepting." else "Access updated for $u")
                            after?.invoke()
                        }
                    }
                }
                if (auto) grant("push")
                else chooser("Permission for $u", listOf("Read only", "Triage", "Write (upload and edit)", "Maintain", "Admin (full control)")) { k -> grant(perms[k - 1]) }
            }
        }
    }

    // ---------------- file writing ----------------
    suspend fun putText(full: String, path: String, branch: String, text: String, msg: String, knownSha: String?): ApiResult {
        val ep = "/repos/$full/contents/${encPath(path)}"
        var sha = knownSha
        if (sha == null) {
            val g = api.call("GET", "$ep?ref=${urlenc(branch)}", quiet = true)
            sha = if (g.ok) g.obj?.str("sha") else null
        }
        val body = jobj("message" to msg, "content" to com.meernasir.githubmanager.net.b64enc(text), "branch" to branch)
        if (!sha.isNullOrEmpty()) body.put("sha", sha)
        return api.call("PUT", ep, body)
    }

    // ---------------- commits with automatic recovery ----------------
    private val uploadRetry = RetryPolicy(maxAttempts = 6, baseDelayMs = 2000, maxDelayMs = 30_000)

    /** blob SHAs already uploaded to GitHub, so a retry never uploads the same file twice. */
    private class CachedBlob(val sha: String, val at: Long)
    private val blobCache = HashMap<String, CachedBlob>()
    private fun blobKey(full: String, f: File) = "$full|${f.absolutePath}|${f.length()}|${f.lastModified()}"
    private fun cachedBlob(key: String): String? {
        val c = blobCache[key] ?: return null
        if (System.currentTimeMillis() - c.at > 20 * 60_000L) { blobCache.remove(key); return null }
        return c.sha
    }

    private fun retryText(what: String, last: ApiResult, waitMs: Long, attempt: Int): String =
        "$what: " + (if (last.code == 0) "network problem" else "GitHub busy (HTTP ${last.code})") +
            ", retrying in ${(waitMs + 999) / 1000} s (try ${attempt + 1} of ${uploadRetry.maxAttempts})"

    /**
     * Creates one commit that applies [entries] on top of the branch head. Every API call has long
     * timeouts and is retried with exponential backoff on network errors, 5xx and rate limits. If the
     * branch moved while we were working (SHA mismatch / "not a fast forward"), the whole commit is
     * rebuilt on the new head using the same blobs. Returns null on success or an error text.
     */
    private suspend fun commitTree(
        full: String, branch: String, msg: String, entries: JSONArray,
        onStatus: (String) -> Unit = {}
    ): String? {
        val base = "/repos/$full"
        val refPath = "$base/git/refs/heads/${encPath(branch)}"
        var lastError = "Commit failed"
        val note = { what: String -> { a: Int, last: ApiResult, w: Long -> onStatus(retryText(what, last, w, a)) } }
        for (round in 1..uploadRetry.maxAttempts) {
            if (round > 1) onStatus("Branch changed, rebuilding commit (try $round of ${uploadRetry.maxAttempts})")
            val ref = api.callRetry("GET", "$base/git/ref/heads/${encPath(branch)}", policy = uploadRetry, onRetry = note("Reading branch"))
            val headSha = ref.obj?.obj("object")?.str("sha")
            if (!ref.ok || headSha == null) return errText(ref)
            val c = api.callRetry("GET", "$base/git/commits/$headSha", policy = uploadRetry, onRetry = note("Reading commit"))
            val baseTree = c.obj?.obj("tree")?.str("sha")
            if (!c.ok || baseTree == null) return errText(c)
            val (treeSha, treeErr) = createTree(base, baseTree, entries, onStatus, note("Creating tree"))
            if (treeSha == null) return treeErr ?: "Could not create the tree"
            val cm = api.callRetry(
                "POST", "$base/git/commits",
                jobj("message" to msg, "tree" to treeSha, "parents" to JSONArray().put(headSha)),
                policy = uploadRetry, onRetry = note("Creating commit")
            )
            val newSha = cm.obj?.str("sha")
            if (!cm.ok || newSha == null) return errText(cm)

            val up = api.callRetry("PATCH", refPath, jobj("sha" to newSha), policy = uploadRetry, onRetry = note("Updating branch"))
            if (up.ok) return null

            // The reply may have been lost although GitHub already moved the branch: check before retrying.
            val check = api.call("GET", "$base/git/ref/heads/${encPath(branch)}", quiet = true, heavy = true)
            if (check.ok && check.obj?.obj("object")?.str("sha") == newSha) return null

            lastError = errText(up)
            if (up.code == 409 || up.code == 422) {
                ErrorLog.log("COMMIT CONFLICT", "PATCH ${refPath.removePrefix(API)}", up.code, "SHA mismatch / not a fast-forward, rebuilding on new head (round $round)")
                delay(((1L shl (round - 1)) * 800L).coerceAtMost(8000L))
                continue
            }
            return lastError
        }
        return lastError
    }

    /**
     * Creates the new tree in small parts. One huge request ("Sorry, your request timed out. It's likely that
     * your input was too large") is what GitHub refuses for folders with many files, so each part is created on
     * top of the previous one, and the part size is halved automatically when GitHub still times out.
     */
    private suspend fun createTree(
        base: String, baseTree: String, entries: JSONArray,
        onStatus: (String) -> Unit, onRetry: (Int, ApiResult, Long) -> Unit
    ): Pair<String?, String?> {
        var batch = 100
        var current = baseTree
        var i = 0
        val total = entries.length()
        while (i < total) {
            val end = minOf(i + batch, total)
            val part = JSONArray()
            for (k in i until end) part.put(entries.get(k))
            if (total > batch) onStatus("Creating tree: $end of $total files")
            val t = api.callRetry("POST", "$base/git/trees", jobj("base_tree" to current, "tree" to part), policy = uploadRetry, onRetry = onRetry)
            val sha = t.obj?.str("sha")
            if (t.ok && sha != null) {
                current = sha
                i = end
                continue
            }
            val tooBig = t.code == 422 && (t.text.contains("timed out", true) || t.text.contains("too large", true))
            if (tooBig && batch > 10) {
                batch = maxOf(10, batch / 2)
                ErrorLog.log("TREE TOO LARGE", "POST ${base.removePrefix("/repos/")}/git/trees", t.code, "retrying with $batch files per part")
                onStatus("GitHub is slow, using smaller parts ($batch files each)")
                continue
            }
            return Pair(null, errText(t))
        }
        return Pair(current, null)
    }

    private class TreeItem(val path: String, val mode: String, val type: String)

    /** Every file (blob, symlink, submodule) inside [folder], found without relying on one huge recursive call. */
    private suspend fun listFolderItems(full: String, branch: String, folder: String): Pair<List<TreeItem>?, String?> {
        val base = "/repos/$full"
        val ref = api.callRetry("GET", "$base/git/ref/heads/${encPath(branch)}", policy = uploadRetry)
        val head = ref.obj?.obj("object")?.str("sha")
        if (!ref.ok || head == null) return Pair(null, errText(ref))
        val c = api.callRetry("GET", "$base/git/commits/$head", policy = uploadRetry)
        var treeSha: String = c.obj?.obj("tree")?.str("sha") ?: ""
        if (!c.ok || treeSha.isEmpty()) return Pair(null, errText(c))

        // walk down to the folder's own tree
        for (seg in folder.split("/").filter { it.isNotEmpty() }) {
            val t = api.callRetry("GET", "$base/git/trees/$treeSha", policy = uploadRetry)
            if (!t.ok) return Pair(null, errText(t))
            val e = t.obj?.arr("tree")?.objects()?.firstOrNull { it.str("path") == seg && it.str("type") == "tree" }
                ?: return Pair(null, "Folder $folder was not found. It may already be deleted.")
            treeSha = e.str("sha")
        }

        val out = ArrayList<TreeItem>()
        suspend fun walk(sha: String, prefix: String, recursive: Boolean): String? {
            val t = api.callRetry("GET", "$base/git/trees/$sha" + (if (recursive) "?recursive=1" else ""), policy = uploadRetry)
            val o = t.obj
            if (!t.ok || o == null) return errText(t)
            val items = o.arr("tree")?.objects() ?: return "Could not read folder contents"
            if (recursive && o.optBoolean("truncated")) {
                // too big for one answer: read it level by level instead
                val t2 = api.callRetry("GET", "$base/git/trees/$sha", policy = uploadRetry)
                val items2 = t2.obj?.arr("tree")?.objects()
                if (!t2.ok || items2 == null) return errText(t2)
                for (it in items2) {
                    if (it.str("type") == "tree") {
                        val err = walk(it.str("sha"), prefix + it.str("path") + "/", true)
                        if (err != null) return err
                    } else out.add(TreeItem(prefix + it.str("path"), it.str("mode", "100644"), it.str("type", "blob")))
                }
                return null
            }
            for (it in items) {
                if (it.str("type") != "tree") out.add(TreeItem(prefix + it.str("path"), it.str("mode", "100644"), it.str("type", "blob")))
            }
            return null
        }
        val err = walk(treeSha, folder.trim('/') + "/", true)
        return if (err != null) Pair(null, err) else Pair(out, null)
    }

    /** Nearest folder that still exists after a delete (git drops folders that become empty). */
    private suspend fun nearestExistingDir(full: String, branch: String, start: String): String {
        var p = start.trim('/')
        while (p.isNotEmpty()) {
            val r = api.call("GET", "/repos/$full/contents/${encPath(p)}?ref=${urlenc(branch)}", quiet = true)
            if (r.ok) return p
            if (r.code == 404) p = p.substringBeforeLast('/', "") else return p
        }
        return ""
    }

    /** Deletes a folder with everything inside it (any depth) in ONE atomic commit, from the parent listing. */
    fun deleteFolder(full: String, branch: String, folderPath: String, parentPath: String) {
        act {
            ErrorLog.feature = "Delete folder"
            val folder = folderPath.trim('/')
            busyShow("Scanning folder contents")
            val (items, err) = listFolderItems(full, branch, folder)
            busyEnd()
            if (items == null) { sayA(err ?: "Could not read the folder"); return@act }
            if (items.isEmpty()) { say("This folder has no files. Nothing to delete."); return@act }
            val subFolders = items.map { it.path.removePrefix("$folder/").substringBeforeLast('/', "") }.filter { it.isNotEmpty() }.toSet().size
            val extra = if (subFolders > 0) " in ${subFolders} sub-folders" else ""
            confirm("Delete folder", "Delete folder $folder and all ${items.size} files inside it$extra? This is done in one commit.", "Delete") {
                act {
                    busyShow("Deleting folder in one commit")
                    val entries = JSONArray()
                    items.forEach { entries.put(jobj("path" to it.path, "mode" to it.mode, "type" to it.type, "sha" to JSONObject.NULL)) }
                    val e = commitTree(full, branch, "Delete folder $folder", entries) { busyText(it) }
                    if (e != null) {
                        busyEnd()
                        ErrorLog.log("FOLDER DELETE FAILED", "$full@$branch $folder", null, e)
                        sayA(e); return@act
                    }
                    busyText("Refreshing")
                    val dest = nearestExistingDir(full, branch, parentPath)
                    busyEnd()
                    say("Folder deleted")
                    replace(Screen.Files(full, branch, dest))
                }
            }
        }
    }

    // ---------------- upload ----------------
    /**
     * Uploads files as blobs and commits them in one commit. Runs inside a foreground service (persistent
     * progress notification + WakeLock + Wi-Fi lock) so Home / minimise / hide does not kill the connection.
     * Blobs that are already uploaded are never sent again when the commit step has to be retried.
     */
    /**
     * Uploads files. A file of about 60 MB or more cannot go through GitHub's blob API reliably (the request is
     * base64, about a third bigger, and GitHub refuses request bodies of roughly 100 MB, so the connection is cut at
     * 70-80%). For such files you choose: Release asset (up to 2 GB), Git LFS, or a normal upload anyway.
     */
    suspend fun uploadFiles(full: String, branch: String, dir: String, msg: String, files: List<UploadFile>): Boolean {
        ErrorLog.feature = "Upload"
        val big = files.filter { File(it.abs).length() > BIG_FILE_BYTES }
        if (big.isEmpty()) return runUpload(full, branch, dir, msg, files, emptyList())
        val choice = askBigFileChoice(big)
        if (choice == 0) {
            sayA("Upload cancelled.")
            return false
        }
        if (choice == 3) return runUpload(full, branch, dir, msg, files, emptyList())
        val rest = files.filter { f -> big.none { it.abs == f.abs } }
        DownloadService.start(ctx, "Uploading large file to $full", upload = true)
        try {
            if (choice == 1) {
                if (!uploadBigAsRelease(full, big)) return false
                return if (rest.isEmpty()) true else runUpload(full, branch, dir, msg, rest, emptyList())
            }
            val pointers = uploadBigAsLfs(full, branch, dir, big) ?: return false
            return runUpload(full, branch, dir, msg, rest, pointers)
        } finally {
            DownloadService.stop(ctx)
        }
    }

    private suspend fun runUpload(
        full: String, branch: String, dir: String, msg: String, files: List<UploadFile>, extra: List<Pair<String, String>>
    ): Boolean {
        val count = files.size + extra.count { it.first != ".gitattributes" }
        val title = "Uploading $count file" + (if (count == 1) "" else "s") + " to $full"
        DownloadService.start(ctx, title, upload = true)
        try {
            return uploadFilesInner(full, branch, dir, msg, files, title, extra)
        } finally {
            DownloadService.stop(ctx)
        }
    }

    /** Result: 0 cancel, 1 Release asset, 2 Git LFS, 3 normal upload anyway. */
    private suspend fun askBigFileChoice(big: List<UploadFile>): Int {
        val biggest = big.maxOf { File(it.abs).length() }
        val tooBig = biggest > REPO_MAX_BYTES
        val labels = ArrayList<String>()
        labels.add("Upload as Release asset (recommended, up to 2 GB)")
        labels.add("Upload with Git LFS (the file stays in the repository)")
        if (!tooBig) labels.add("Normal upload anyway (can fail for big files)")
        labels.add("Cancel")
        val result = CompletableDeferred<Int>()
        val first = File(big[0].abs).name
        val title = (if (big.size == 1) "$first is ${fmtSize(biggest)}" else "${big.size} big files, largest ${fmtSize(biggest)}") +
            ". GitHub cannot take uploads this big as a normal repository commit. Choose how to upload"
        dialog = AppDialog.Chooser(title, labels) { i ->
            result.complete(
                when {
                    i == 1 -> 1
                    i == 2 -> 2
                    i == labels.size -> 0
                    else -> 3
                }
            )
        }
        // closing the list with Back counts as Cancel
        val watcher = viewModelScope.launch {
            delay(1500)
            while (!result.isCompleted) {
                if (dialog == null) {
                    delay(800)
                    if (!result.isCompleted) result.complete(0)
                } else {
                    delay(500)
                }
            }
        }
        val r = result.await()
        watcher.cancel()
        return r
    }

    private fun bigProgress(index: Int, count: Int, name: String, sent: Long, len: Long, title: String) {
        val frac = if (len > 0) sent.toFloat() / len else 1f
        val all = (index + frac) / count
        busyProgress("Uploading large file ${index + 1} of $count: $name", all, "${fmtSize(sent)} of ${fmtSize(len)}")
        DownloadService.progress(ctx, title, (all * 100).toInt().coerceIn(0, 100), "$name ${(frac * 100).toInt()}%", upload = true)
    }

    /** Raw binary upload to a Release (tag large-files). GitHub accepts up to 2 GB per file there. */
    private suspend fun uploadBigAsRelease(full: String, big: List<UploadFile>): Boolean {
        val title = "Uploading large file to $full"
        busyShow("Preparing large file upload")
        val branch = "main"
        for ((idx, f) in big.withIndex()) {
            val file = File(f.abs)
            val err = largeFiles.releaseUpload(
                full, defaultBranchOf(full) ?: branch, "large-files", file, file.name,
                { sent, len -> bigProgress(idx, big.size, file.name, sent, len, title) },
                { busyText(it) }
            )
            if (err != null) {
                busyEnd()
                ErrorLog.log("LARGE FILE UPLOAD FAILED", "$full ${file.name}", null, err)
                sayA("Upload failed for ${file.name}: $err")
                return false
            }
        }
        busyEnd()
        sayA("Uploaded as Release asset (tag large-files). Open https://github.com/$full/releases/tag/large-files to download it.")
        return true
    }

    private suspend fun defaultBranchOf(full: String): String? {
        val r = api.call("GET", "/repos/$full", quiet = true)
        return r.obj?.str("default_branch")?.ifEmpty { null }
    }

    /**
     * Git LFS: the file's bytes go to GitHub's LFS storage and the commit gets a small pointer file at the same
     * path, plus a .gitattributes line. Returns the extra files for the commit, or null when it failed.
     */
    private suspend fun uploadBigAsLfs(full: String, branch: String, dir: String, big: List<UploadFile>): List<Pair<String, String>>? {
        val title = "Uploading large file to $full"
        busyShow("Preparing Git LFS upload")
        val out = ArrayList<Pair<String, String>>()
        val tracked = ArrayList<String>()
        for ((idx, f) in big.withIndex()) {
            val file = File(f.abs)
            val res = largeFiles.lfsUpload(
                full, branch, file,
                { sent, len -> bigProgress(idx, big.size, file.name, sent, len, title) },
                { busyText(it) }
            )
            if (res.oid == null) {
                busyEnd()
                ErrorLog.log("LARGE FILE UPLOAD FAILED", "$full ${file.name} (Git LFS)", null, res.error ?: "")
                sayA("Git LFS upload failed for ${file.name}: ${res.error}")
                return null
            }
            val path = ((if (dir.isNotEmpty()) "$dir/" else "") + f.rel).replace("\\", "/").trimStart('/')
            out.add(Pair(path, "version https://git-lfs.github.com/spec/v1\noid sha256:${res.oid}\nsize ${res.size}\n"))
            tracked.add(path)
        }
        busyEnd()
        val old = readRepoText(full, branch, ".gitattributes") ?: ""
        val attrs = StringBuilder(old)
        if (old.isNotEmpty() && !old.endsWith("\n")) attrs.append('\n')
        for (p in tracked) {
            val line = p.replace(" ", "[[:space:]]") + " filter=lfs diff=lfs merge=lfs -text"
            if (!old.contains(line)) attrs.append(line).append('\n')
        }
        out.add(Pair(".gitattributes", attrs.toString()))
        return out
    }

    private suspend fun uploadFilesInner(
        full: String, branch: String, dir: String, msg: String, files: List<UploadFile>, title: String,
        extra: List<Pair<String, String>> = emptyList()
    ): Boolean {
        val total = files.size
        busyShow("Preparing upload")
        val base = "/repos/$full"
        var lastNotified = -1

        fun repoPath(f: UploadFile): String =
            ((if (dir.isNotEmpty()) "$dir/" else "") + f.rel).replace("\\", "/").trimStart('/')

        fun finish(ok: Boolean, text: String): Boolean {
            busyEnd()
            if (!ok) ErrorLog.log("UPLOAD FAILED", "$full@$branch", null, text)
            sayA(text)
            return ok
        }

        fun pushNotif(pct: Int, text: String) {
            if (pct != lastNotified) {
                lastNotified = pct
                DownloadService.progress(ctx, title, pct, text, upload = true)
            }
        }

        fun prog(i: Int, f: UploadFile, sent: Long, len: Long) {
            val frac = if (len > 0) sent.toFloat() / len else 1f
            val all = ((i - 1) + frac) / total
            busyProgress("Uploading file $i of $total: ${f.rel}", all, "${fmtSize(sent)} of ${fmtSize(len)}")
            pushNotif((all * 100).toInt().coerceIn(0, 100), "File $i of $total: ${f.rel}")
        }

        val onRetry = { what: String ->
            { a: Int, last: ApiResult, w: Long ->
                val t = retryText(what, last, w, a)
                busyText(t)
                DownloadService.progress(ctx, title, -1, t, upload = true)
            }
        }

        val ref = api.callRetry("GET", "$base/git/ref/heads/${encPath(branch)}", policy = uploadRetry, quiet = true, onRetry = onRetry("Reading branch"))
        val refObj = ref.obj?.obj("object")
        if (!ref.ok || refObj == null) {
            if (ref.code == 404 || ref.code == 409) {
                if (extra.isNotEmpty()) return finish(false, "Git LFS needs a repository that already has a commit. Upload a small file first, then upload the big one.")
                // empty repository: first file creates the branch
                for ((idx, f) in files.withIndex()) {
                    val i = idx + 1
                    val rp = repoPath(f)
                    busyProgress("Uploading file $i of $total: ${f.rel}", (i - 1f) / total)
                    pushNotif((((i - 1f) / total) * 100).toInt(), "File $i of $total: ${f.rel}")
                    var attempt = 0
                    var r: ApiResult
                    while (true) {
                        attempt++
                        val g = api.call("GET", "$base/contents/${encPath(rp)}?ref=${urlenc(branch)}", quiet = true, heavy = true)
                        val sha = if (g.ok) g.obj?.str("sha") else null
                        var pre = "{\"message\":" + JSONObject.quote(msg)
                        if (i != 1 || sha != null) pre += ",\"branch\":" + JSONObject.quote(branch)
                        if (!sha.isNullOrEmpty()) pre += ",\"sha\":" + JSONObject.quote(sha)
                        pre += ",\"content\":\""
                        r = api.uploadBase64("PUT", "$base/contents/${encPath(rp)}", File(f.abs), pre, "\"}") { s, l -> prog(i, f, s, l) }
                        if (r.ok) break
                        val again = isTransient(r) || r.code == 409 || r.code == 422
                        if (!again || attempt >= uploadRetry.maxAttempts || uploadRetry.giveUpOnWait(r)) break
                        val w = uploadRetry.delayFor(attempt, r)
                        ErrorLog.log("UPLOAD RETRY ${attempt + 1}/${uploadRetry.maxAttempts}", f.rel, r.code, "waiting $w ms")
                        onRetry("File $i of $total")(attempt, r, w)
                        delay(w)
                    }
                    if (!r.ok) return finish(false, "Upload failed for ${f.rel}: ${errText(r)}")
                }
                val okEmpty = finish(true, "$total files uploaded")
                offerAutoUpdate(full, branch, files)
                return okEmpty
            }
            return finish(false, errText(ref))
        }

        val entries = JSONArray()
        val usedKeys = ArrayList<String>()
        // files that are already in the repository with exactly the same content are not sent again
        busyText("Checking which files changed")
        val remoteShas = remoteBlobShas(base, refObj.str("sha"))
        var skipped = 0
        for ((idx, f) in files.withIndex()) {
            val i = idx + 1
            val file = File(f.abs)
            val remote = remoteShas?.get(repoPath(f))
            if (remote != null) {
                busyProgress("Checking file $i of $total: ${f.rel}", (i - 1f) / total)
                if (gitBlobSha(file) == remote) {
                    skipped++
                    continue
                }
            }
            val key = blobKey(full, file)
            usedKeys.add(key)
            busyProgress("Uploading file $i of $total: ${f.rel}", (i - 1f) / total)
            var sha = cachedBlob(key)
            if (sha == null) {
                val r = api.uploadBase64Retry(
                    "POST", "$base/git/blobs", file,
                    "{\"encoding\":\"base64\",\"content\":\"", "\"}",
                    policy = uploadRetry, onRetry = onRetry("File $i of $total")
                ) { s, l -> prog(i, f, s, l) }
                sha = r.obj?.str("sha")
                if (r.code != 201 || sha.isNullOrEmpty()) {
                    val hint = if (file.length() > BIG_FILE_BYTES) " Big files fail more often: upload it as a Release asset or with Git LFS instead." else ""
                    return finish(false, "Upload failed for ${f.rel}: ${errText(r)}$hint")
                }
                blobCache[key] = CachedBlob(sha, System.currentTimeMillis())
            } else {
                busyProgress("File $i of $total already uploaded: ${f.rel}", i.toFloat() / total)
            }
            val mode = if (f.rel.substringAfterLast("/") == "gradlew") "100755" else "100644"
            entries.put(jobj("path" to repoPath(f), "mode" to mode, "type" to "blob", "sha" to sha))
        }

        for ((p, text) in extra) {
            entries.put(jobj("path" to p, "mode" to "100644", "type" to "blob", "content" to text))
        }
        if (entries.length() == 0) {
            return finish(true, "All $total files are already in the repository with the same content. Nothing to upload.")
        }
        busyText("Creating commit")
        pushNotif(100, "Creating commit")
        DownloadService.progress(ctx, title, 100, "Creating commit...", upload = true)
        val err = commitTree(full, branch, msg, entries) { t ->
            busyText(t)
            DownloadService.progress(ctx, title, 100, t, upload = true)
        }
        if (err != null) return finish(false, "$err (your uploaded files are kept, upload again and they will not be sent twice)")
        usedKeys.forEach { blobCache.remove(it) }
        val okAll = finish(true, "${total - skipped} files uploaded in one commit" + (if (skipped > 0) ", $skipped unchanged files skipped" else ""))
        offerAutoUpdate(full, branch, files)
        return okAll
    }

    // ---------------- APK rename (synced) ----------------
    private sealed class RemoteRename {
        class Done(val origin: ApkOrigin) : RemoteRename()
        object Gone : RemoteRename()
        class Fail(val msg: String) : RemoteRename()
    }

    private fun cleanApkName(raw: String): String? {
        var n = raw.trim().replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim('.', ' ')
        if (n.lowercase().endsWith(".apk")) n = n.dropLast(4).trimEnd('.', ' ')
        if (n.isEmpty() || n.length > 150) return null
        return "$n.apk"
    }

    /** Asks for a new name, then renames the APK on GitHub (repository file or release asset) and on the phone. */
    fun renameApkFlow(f: File) {
        val cur = if (f.name.lowercase().endsWith(".apk")) f.name.dropLast(4) else f.name
        askText("Rename APK", "New name (.apk is added automatically)", cur) { raw ->
            val newName = cleanApkName(raw)
            when {
                newName == null -> say("Please enter a valid name")
                newName == f.name -> say("The name is unchanged")
                else -> act { renameApk(f, newName) }
            }
        }
    }

    private suspend fun renameRemote(o: ApkOrigin, newName: String): RemoteRename {
        if (o.kind == "release") {
            if (o.assetId == 0L) return RemoteRename.Gone
            busyText("Renaming release asset on GitHub")
            val r = api.callRetry("PATCH", "/repos/${o.full}/releases/assets/${o.assetId}", jobj("name" to newName), heavy = false)
            return when {
                r.ok -> RemoteRename.Done(ApkOrigin("release", o.full, o.branch, o.path, o.assetId, newName))
                r.code == 404 -> RemoteRename.Gone
                r.code == 422 -> RemoteRename.Fail("A release asset named $newName already exists")
                else -> RemoteRename.Fail(errText(r))
            }
        }
        // repository file: move = add new path + remove old path, atomically in one commit, same blob (no re-upload)
        busyText("Renaming file in repository")
        val old = o.path
        val newPath = if (old.contains("/")) old.substringBeforeLast('/') + "/" + newName else newName
        val g = api.callRetry("GET", "/repos/${o.full}/contents/${encPath(old)}?ref=${urlenc(o.branch)}", heavy = false, quiet = true)
        if (g.code == 404) return RemoteRename.Gone
        val sha = g.obj?.str("sha")
        if (!g.ok || sha.isNullOrEmpty()) return RemoteRename.Fail(errText(g))
        val ex = api.callRetry("GET", "/repos/${o.full}/contents/${encPath(newPath)}?ref=${urlenc(o.branch)}", heavy = false, quiet = true)
        if (ex.ok) return RemoteRename.Fail("A file named $newName already exists in the repository folder")
        if (ex.code != 404) return RemoteRename.Fail(errText(ex))
        val entries = JSONArray()
        entries.put(jobj("path" to newPath, "mode" to "100644", "type" to "blob", "sha" to sha))
        entries.put(jobj("path" to old, "mode" to "100644", "type" to "blob", "sha" to JSONObject.NULL))
        val err = commitTree(o.full, o.branch, "Rename ${old.substringAfterLast('/')} to $newName", entries) { busyText(it) }
        return if (err == null) RemoteRename.Done(ApkOrigin("repo", o.full, o.branch, newPath, 0, newName)) else RemoteRename.Fail(err)
    }

    suspend fun renameApk(f: File, newName: String) {
        val target = File(f.parentFile, newName)
        if (target.exists()) { sayA("A file named $newName already exists in the APK folder"); return }
        val origin = prefs.apkOrigin(f.name)
        busyShow("Renaming APK")
        var newOrigin: ApkOrigin? = null
        var gone = false
        if (origin != null) {
            when (val r = renameRemote(origin, newName)) {
                is RemoteRename.Done -> newOrigin = r.origin
                is RemoteRename.Gone -> gone = true
                is RemoteRename.Fail -> {
                    busyEnd()
                    ErrorLog.log("APK RENAME FAILED", "${origin.full} ${origin.path.ifEmpty { origin.remoteName }}", null, r.msg)
                    sayA("Rename cancelled. GitHub could not be updated: ${r.msg} Nothing was changed.")
                    return
                }
            }
        }
        val ok = withContext(Dispatchers.IO) {
            try {
                f.renameTo(target) || run { f.copyTo(target, overwrite = false); f.delete(); target.exists() }
            } catch (e: Exception) {
                ErrorLog.logException("APK RENAME FAILED", f.absolutePath, e)
                false
            }
        }
        busyEnd()
        if (!ok) {
            sayA("Could not rename the file on this phone." + if (newOrigin != null) " It was already renamed on GitHub." else "")
            if (newOrigin != null) prefs.setApkOrigin(f.name, newOrigin)
            return
        }
        prefs.setApkOrigin(f.name, null)
        if (newOrigin != null) prefs.setApkOrigin(newName, newOrigin)
        sayA(
            when {
                newOrigin != null -> "Renamed to $newName on GitHub and on this phone"
                gone -> "Renamed to $newName on this phone. The GitHub copy was no longer there."
                else -> "Renamed to $newName on this phone. No GitHub link is saved for this APK, so only the phone file changed."
            }
        )
        refresh()
    }

    private var pendingMulti: ((List<Uri>) -> Unit)? = null
    private var pendingSingle: ((Uri?) -> Unit)? = null
    var pickMultiTick by mutableStateOf(0)
    var pickSingleTick by mutableStateOf(0)

    fun requestSystemMulti(cb: (List<Uri>) -> Unit) { pendingMulti = cb; pickMultiTick++ }
    fun requestSystemSingle(cb: (Uri?) -> Unit) { pendingSingle = cb; pickSingleTick++ }
    fun onSystemMulti(uris: List<Uri>) { val c = pendingMulti; pendingMulti = null; if (uris.isNotEmpty()) c?.invoke(uris) }
    fun onSystemSingle(uri: Uri?) { val c = pendingSingle; pendingSingle = null; if (uri != null) c?.invoke(uri) }

    private fun repoPathOf(dir: String, f: UploadFile): String =
        ((if (dir.isNotEmpty()) "$dir/" else "") + f.rel).replace("\\", "/").trimStart('/')

    private fun commitAndUpload(full: String, branch: String, dir: String, list: List<UploadFile>, depth: Int?) {
        for (f in list) {
            if (File(f.abs).length() > 2000L * 1048576) { say("${f.rel} is larger than 2 GB and cannot be uploaded."); return }
        }
        val zips = list.filter { it.rel.lowercase().endsWith(".zip") }
        if (zips.isEmpty()) {
            proceedCommit(full, branch, dir, list, depth, null)
        } else {
            askZipMode(full, branch, dir, list, zips, depth)
        }
    }

    /** Asks for the commit message, uploads, and then runs [after] when the upload worked. */
    private fun proceedCommit(full: String, branch: String, dir: String, list: List<UploadFile>, depth: Int?, after: (suspend () -> Unit)?) {
        val def = "Update from GitHub Manager"
        askText("Commit message", "Commit message", def) { m ->
            val msg = m.trim().ifEmpty { def }
            if (depth != null) popTo(depth)
            act {
                val ok = uploadFiles(full, branch, dir, msg, list)
                if (ok && after != null) after()
                refresh()
            }
        }
    }

    // ---------------- Open with / Share: files and folders sent to this app ----------------
    /** A path on the phone for file:// and external-storage document URIs, or null when the content must be copied. */
    private fun localPathOf(u: Uri): File? {
        if (u.scheme == "file") return u.path?.let { File(it) }?.takeIf { it.canRead() }
        if (u.scheme == "content" && u.authority == "com.android.externalstorage.documents") {
            val id = try { android.provider.DocumentsContract.getDocumentId(u) } catch (e: Exception) { return null }
            val vol = id.substringBefore(':')
            val rel = id.substringAfter(':', "")
            val base = if (vol == "primary") "/storage/emulated/0" else "/storage/$vol"
            val f = File(if (rel.isEmpty()) base else "$base/$rel")
            return if (f.exists() && f.canRead()) f else null
        }
        return null
    }

    private fun addFolderFiles(dir: File, rel: String, out: MutableList<UploadFile>) {
        val kids = dir.listFiles() ?: return
        for (f in kids.sortedBy { it.name.lowercase() }) {
            if (out.size >= 5000) return
            if (f.isDirectory) {
                if (f.name != ".git") addFolderFiles(f, rel + "/" + f.name, out)
            } else {
                out.add(UploadFile(f.absolutePath, rel + "/" + f.name))
            }
        }
    }

    private fun incomingFiles(uris: List<Uri>): List<UploadFile> {
        val cache = File(ctx.cacheDir, "incoming")
        cache.deleteRecursively()
        cache.mkdirs()
        val out = ArrayList<UploadFile>()
        for (u in uris) {
            val local = localPathOf(u)
            if (local != null && local.isDirectory) {
                addFolderFiles(local, local.name, out)
            } else if (local != null && local.isFile) {
                out.add(UploadFile(local.absolutePath, local.name))
            } else {
                val r = Storage.copyUri(ctx, u, cache)
                if (r != null) out.add(UploadFile(r.first.absolutePath, r.second))
            }
        }
        return out
    }

    /** Files or folders sent with "Open with" or Share: pick a repository, then the same options as Attach. */
    fun handleIncoming(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (prefs.token.isEmpty()) {
            sayA("Sign in to GitHub Manager first, then send the files again.")
            return
        }
        act {
            ErrorLog.feature = "Open with / Share"
            busyShow("Preparing the files")
            val list = withContext(Dispatchers.IO) { incomingFiles(uris) }
            busyEnd()
            if (list.isEmpty()) {
                sayA("Could not read what was sent to GitHub Manager. For a folder, turn on All files access for this app in Android settings, then try again.")
                return@act
            }
            if (list.size == 1 && offerKeyFile(list[0])) return@act
            chooseRepoForIncoming(list)
        }
    }

    /** A keystore or a signing key backup that was sent to the app: offer to use it. Returns true when a question was asked. */
    private fun offerKeyFile(f: UploadFile): Boolean {
        val n = f.rel.lowercase()
        val isKeystore = n.endsWith(".jks") || n.endsWith(".keystore") || n.endsWith(".p12") || n.endsWith(".pfx")
        var isBackup = false
        if (n.endsWith(".json")) {
            val file = File(f.abs)
            if (file.length() < 5L * 1024 * 1024) {
                val head = try { file.readText().take(200000) } catch (e: Exception) { "" }
                isBackup = head.contains("\"keystore\"") && head.contains("\"alias\"")
            }
        }
        if (!isKeystore && !isBackup) return false
        dialog = AppDialog.Info(
            if (isBackup) "Signing key backup" else "Signing key",
            if (isBackup) "${f.rel} is a signing key backup. Restore it as your signing key?" else "Use ${f.rel} as your signing key?",
            if (isBackup) "Restore" else "Use it", {
                if (isBackup) {
                    restoreKeyFromFile(f.abs, f.rel)
                } else {
                    val dest = File(keyDir(), f.rel)
                    val ok = try { if (dest.absolutePath != f.abs) File(f.abs).copyTo(dest, overwrite = true); true } catch (e: Exception) { false }
                    if (ok) importKeyFromFile(dest.absolutePath, f.rel) else say("Could not copy the key file")
                }
            },
            "Upload to a repository instead", { chooseRepoForIncoming(listOf(f)) }
        )
        return true
    }

    private fun incomingTitle(list: List<UploadFile>): String =
        if (list.size == 1) list[0].rel else "${list.size} files"

    private fun chooseRepoForIncoming(list: List<UploadFile>) {
        act {
            if (repos == null && !loadReposNow()) return@act
            val all = (repos ?: emptyList()).filter { !it.archived }
            if (all.isEmpty()) { sayA("You have no repository yet. Create one first."); return@act }
            askText("Choose the repository", "Type part of its name to search, or leave empty to see all", "") { q ->
                val key = q.trim().lowercase()
                val found = all.filter { key.isEmpty() || it.fullName.lowercase().contains(key) }
                if (found.isEmpty()) {
                    say("No repository matches $q")
                    chooseRepoForIncoming(list)
                } else {
                    val shown = found.take(150)
                    val labels = shown.map { (if (it.isPrivate) "Private, " else "") + it.fullName }
                    chooser("Send ${incomingTitle(list)} to which repository?", labels) { i -> chooseFolderForIncoming(shown[i - 1], list) }
                }
            }
        }
    }

    private fun chooseFolderForIncoming(repo: Repo, list: List<UploadFile>) {
        chooser("Where in ${repo.name}?", listOf("Repository root", "A folder in the repository (type its path)")) { i ->
            if (i == 1) {
                startIncomingUpload(repo, "", list)
            } else {
                askText("Folder", "Folder path inside the repository, for example docs/images. It is created if it does not exist.", "") { p ->
                    startIncomingUpload(repo, p.trim().trim('/'), list)
                }
            }
        }
    }

    /** From here it is the same as Attach: zip choices, big file choices, commit message, upload. */
    private fun startIncomingUpload(repo: Repo, dir: String, list: List<UploadFile>) {
        go(Screen.Files(repo.fullName, repo.defaultBranch, dir))
        commitAndUpload(repo.fullName, repo.defaultBranch, dir, list, null)
    }

    // ---------------- zip files: extract after upload ----------------
    private class ZipInfo(val files: Int, val singleRoot: String?)

    private fun openZip(f: File): java.util.zip.ZipFile = try {
        java.util.zip.ZipFile(f)
    } catch (e: IllegalArgumentException) {
        java.util.zip.ZipFile(f, Charsets.ISO_8859_1) // old zips with non-UTF-8 names
    }

    /** A safe path inside the zip, or null for entries that must be ignored (../, absolute paths, __MACOSX, .git). */
    private fun cleanZipName(name: String): String? {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.contains("..") || parts[0].contains(':')) return null
        if (parts.contains("__MACOSX") || parts.contains(".git") || parts.last() == ".DS_Store") return null
        return parts.joinToString("/")
    }

    private fun inspectZip(zip: File): ZipInfo? = try {
        openZip(zip).use { z ->
            val names = z.entries().toList().filter { !it.isDirectory }.mapNotNull { cleanZipName(it.name) }
            val tops = names.filter { it.contains('/') }.map { it.substringBefore('/') }.toSet()
            ZipInfo(names.size, if (tops.size == 1 && names.all { it.contains('/') }) tops.first() else null)
        }
    } catch (e: Exception) {
        null
    }

    private fun askZipMode(full: String, branch: String, dir: String, list: List<UploadFile>, zips: List<UploadFile>, depth: Int?) {
        val title = (if (zips.size == 1) File(zips[0].abs).name else "${zips.size} zip files") + ": what should happen?"
        val labels = listOf(
            "Upload and extract it in the repository (GitHub does it, nothing more to do)",
            "Extract on the phone, then upload the files",
            "Upload the zip file only",
            "Cancel"
        )
        chooser(title, labels) { i ->
            when (i) {
                1 -> zipRepoExtract(full, branch, dir, list, zips, depth)
                2 -> zipPhoneExtract(full, branch, dir, list, zips, depth)
                3 -> proceedCommit(full, branch, dir, list, depth, null)
                else -> { }
            }
        }
    }

    /** A zip with one folder inside: put its files directly here, or keep the folder? */
    private fun askFlatten(zips: List<UploadFile>, onChoice: (Boolean) -> Unit) {
        val root = zips.firstNotNullOfOrNull { inspectZip(File(it.abs))?.singleRoot }
        if (root == null) {
            onChoice(true)
            return
        }
        chooser("The zip has one folder inside: $root. Where should the files go?", listOf("Directly here (without the folder name)", "Inside a folder named $root")) { i ->
            onChoice(i == 1)
        }
    }

    private fun zipRepoExtract(full: String, branch: String, dir: String, list: List<UploadFile>, zips: List<UploadFile>, depth: Int?) {
        val big = zips.firstOrNull { File(it.abs).length() > BIG_FILE_BYTES }
        if (big != null) {
            // too big for a normal commit: the zip goes up as a Release file (raw bytes, up to 2 GB) and GitHub unpacks it from there
            zipRepoExtractBig(full, branch, dir, list, zips, depth)
            return
        }
        askFlatten(zips) { flatten ->
            proceedCommit(full, branch, dir, list, depth) {
                runUnzipWorkflow(full, branch, zips.map { repoPathOf(dir, it) }, dir, flatten)
            }
        }
    }

    private fun zipRepoExtractBig(full: String, branch: String, dir: String, list: List<UploadFile>, zips: List<UploadFile>, depth: Int?) {
        askFlatten(zips) { flatten ->
            val others = list.filter { f -> zips.none { it.abs == f.abs } }
            if (others.isEmpty()) {
                if (depth != null) popTo(depth)
                act {
                    uploadZipsAsAssetsAndExtract(full, branch, dir, zips, flatten)
                    refresh()
                }
            } else {
                proceedCommit(full, branch, dir, others, depth) { uploadZipsAsAssetsAndExtract(full, branch, dir, zips, flatten) }
            }
        }
    }

    /** Uploads each big zip as a Release file, then the extraction workflow downloads it there, unpacks it and commits the files. */
    private suspend fun uploadZipsAsAssetsAndExtract(full: String, branch: String, dir: String, zips: List<UploadFile>, flatten: Boolean) {
        withForeground("Uploading zip to $full") {
            ErrorLog.feature = "Zip extract (big)"
            val title = "Uploading zip to $full"
            val tag = "ghm-zip"
            val entries = ArrayList<String>()
            busyShow("Preparing the zip upload")
            for ((idx, z) in zips.withIndex()) {
                val file = File(z.abs)
                val name = "z" + (System.currentTimeMillis() / 1000) + "-" + idx + ".zip"
                val err = largeFiles.releaseUpload(
                    full, defaultBranchOf(full) ?: branch, tag, file, name,
                    { sent, len -> bigProgress(idx, zips.size, file.name, sent, len, title) },
                    { busyText(it) }
                )
                if (err != null) {
                    busyEnd()
                    ErrorLog.log("ZIP UPLOAD FAILED", "$full ${file.name}", null, err)
                    sayA("Upload failed for ${file.name}: $err")
                    return@withForeground
                }
                entries.add("release:$tag:$name")
            }
            busyEnd()
            runUnzipWorkflow(full, branch, entries, dir, flatten)
        }
    }

    private fun zipPhoneExtract(full: String, branch: String, dir: String, list: List<UploadFile>, zips: List<UploadFile>, depth: Int?) {
        askFlatten(zips) { flatten ->
            act {
                withForeground("Extracting the zip") {
                    ErrorLog.feature = "Zip extract"
                    busyShow("Extracting the zip on the phone")
                    val cache = File(ctx.cacheDir, "unzipped")
                    withContext(Dispatchers.IO) { cache.deleteRecursively(); cache.mkdirs() }
                    val all = ArrayList<UploadFile>()
                    var err: String? = null
                    for ((idx, z) in zips.withIndex()) {
                        val zf = File(z.abs)
                        val prefix = if (zips.size > 1) zf.nameWithoutExtension else ""
                        val outDir = File(cache, "z$idx")
                        outDir.mkdirs()
                        val (files, e) = extractZipToCache(zf, outDir, flatten, inspectZip(zf)?.singleRoot, prefix) { n, count, name ->
                            busyProgress("Extracting ${zf.name}: file $n of $count", if (count > 0) n.toFloat() / count else 0f, name)
                        }
                        if (e != null) { err = e; break }
                        all.addAll(files)
                    }
                    busyEnd()
                    if (err != null) { sayA(err); return@withForeground }
                    val total = list.filter { f -> zips.none { it.abs == f.abs } } + all
                    if (total.isEmpty()) { sayA("The zip has no files."); return@withForeground }
                    proceedCommit(full, branch, dir, total, depth, null)
                }
            }
        }
    }

    private suspend fun extractZipToCache(
        zip: File, outDir: File, flatten: Boolean, singleRoot: String?, folderPrefix: String,
        onFile: (Int, Int, String) -> Unit = { _, _, _ -> }
    ): Pair<List<UploadFile>, String?> = withContext(Dispatchers.IO) {
        val out = ArrayList<UploadFile>()
        try {
            openZip(zip).use { z ->
                var total = 0L
                val fileEntries = z.entries().toList().filter { !it.isDirectory }
                var seen = 0
                for (e in fileEntries) {
                    seen++
                    if (seen % 20 == 0 || seen == fileEntries.size) onFile(seen, fileEntries.size, e.name.substringAfterLast('/'))
                    val n = cleanZipName(e.name) ?: continue
                    var rel = if (flatten && singleRoot != null && n.startsWith("$singleRoot/")) n.substring(singleRoot.length + 1) else n
                    if (rel.isEmpty()) continue
                    if (folderPrefix.isNotEmpty()) rel = "$folderPrefix/$rel"
                    if (out.size >= 5000) return@withContext Pair(out, "The zip has more than 5000 files. Choose \"Upload and extract it in the repository\" instead: GitHub unpacks any number of files.")
                    val target = File(outDir, rel)
                    if (!target.canonicalPath.startsWith(outDir.canonicalPath + File.separator)) continue
                    target.parentFile?.mkdirs()
                    z.getInputStream(e).use { ins -> target.outputStream().use { ins.copyTo(it) } }
                    total += target.length()
                    if (total > 3L * 1024 * 1024 * 1024) return@withContext Pair(out, "The zip is larger than 3 GB when extracted.")
                    out.add(UploadFile(target.absolutePath, rel))
                }
            }
            Pair(out, null)
        } catch (e: Exception) {
            Pair(out, "Could not extract ${zip.name}: ${e.message}")
        }
    }

    /** The zip is now in the repository: a GitHub Actions run unpacks it there, deletes the zip and commits the files. */
    private suspend fun runUnzipWorkflow(full: String, branch: String, zipPaths: List<String>, dest: String, flatten: Boolean) {
        withForeground("Extracting zip in $full") {
            ErrorLog.feature = "Zip extract"
            val base = "/repos/$full"
            val job = currentCoroutineContext()[Job]
            busyShow("Preparing the extraction", "Stop waiting") { job?.cancel() }
            try {
                api.call("PUT", "$base/actions/permissions", jobj("enabled" to true, "allowed_actions" to "all"))
                api.call("PUT", "$base/actions/permissions/workflow", jobj("default_workflow_permissions" to "write", "can_approve_pull_request_reviews" to false))
                val kerr = ensureAutoUpdateKit(full, branch)
                if (kerr != null) { busyEnd(); sayA(kerr); return@withForeground }
                val pr = putText(full, ".github/workflows/$WF_UNZIP", branch, buildUnzipYaml(), "Update unzip workflow", null)
                if (!pr.ok) { busyEnd(); sayA(errText(pr)); return@withForeground }
                val ok = runWorkflow(
                    full, WF_UNZIP,
                    jobj("ref" to branch, "inputs" to jobj("zips" to zipPaths.joinToString("|"), "dest" to dest, "flatten" to flatten.toString())),
                    "extraction"
                )
                busyEnd()
                if (ok) sayA("The zip was extracted in the repository.")
            } catch (e: CancellationException) {
                busy = null
                throw e
            }
        }
    }

    fun attach(full: String, branch: String, dir: String) {
        val sds = Storage.sdCards(ctx)
        val labels = mutableListOf("Internal storage")
        val roots = mutableListOf("/storage/emulated/0" to "Internal storage")
        for (sd in sds) { labels.add("SD Card (${sd.name})"); roots.add(sd.path to "SD Card (${sd.name})") }
        labels.add("System file picker (no extra permission needed)")
        chooser("Attach files or folders from", labels) { i ->
            if (i == labels.size) {
                requestSystemMulti { uris ->
                    act {
                        busyShow("Preparing files")
                        val list = withContext(Dispatchers.IO) {
                            val cache = File(ctx.cacheDir, "uploads")
                            cache.deleteRecursively()
                            uris.mapNotNull { Storage.copyUri(ctx, it, cache) }.map { UploadFile(it.first.absolutePath, it.second) }
                        }
                        busyEnd()
                        if (list.isEmpty()) say("Could not read the selected files") else commitAndUpload(full, branch, dir, list, null)
                    }
                }
            } else {
                val (root, title) = roots[i - 1]
                val depth = stack.size
                go(Screen.Picker(true, root, title, onMulti = { list -> commitAndUpload(full, branch, dir, list.map { UploadFile(it.abs, it.rel) }, depth) }))
            }
        }
    }

    // ---------------- signing ----------------
    fun hasSavedKey(): Boolean {
        if (prefs.keyPath.isEmpty() || prefs.keyAlias.isEmpty() || prefs.keyPass.isEmpty()) return false
        return try { File(prefs.keyPath).exists() } catch (_: Exception) { false }
    }

    private fun keyChanged() { keyTick++; if (stack.lastOrNull()?.screen is Screen.KeyProfile) refresh() }

    private fun saveKey(path: String, alias: String, pass: String) {
        prefs.keyPath = path
        prefs.keyAlias = alias
        prefs.keyPass = pass
        prefs.keyPass2 = ""
        prefs.keyVer = System.currentTimeMillis().toString()
        keyChanged()
    }

    suspend fun createKeyAuto(aliasIn: String? = null, passIn: String? = null): Boolean {
        val alias = aliasIn ?: "release"
        val pass = passIn ?: KeyTools.randomPassword(14)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dest = File(keyDir(), "release_$stamp.p12")
        busyShow("Creating your signing key. This takes a few seconds")
        val res = withContext(Dispatchers.Default) { KeyTools.generateKeystore(dest, alias, pass, prefs.user.ifEmpty { "Developer" }) }
        busyEnd()
        if (res.isFailure) {
            sayA("Key creation failed: ${res.exceptionOrNull()?.message}")
            return false
        }
        saveKey(dest.absolutePath, alias, pass)
        val info = "Alias: $alias\nPassword: $pass\nFile: ${dest.absolutePath}\n\n" +
            "The key is saved on this phone and used automatically for all your repositories. " +
            "Keep a backup of the file and this password. Apps signed with this key can only be updated by the same key."
        announce("Signing key created. Alias $alias. Password is shown on screen.")
        suspendCoroutine<Unit> { cont ->
            dialog = AppDialog.Info(
                "Signing key created", info,
                "Copy and continue", { copyText(info, "Key details"); cont.resume(Unit) },
                "Continue", { cont.resume(Unit) }, cancelable = false
            )
        }
        return true
    }

    private fun keyIsValid(): Boolean {
        if (!hasSavedKey()) return false
        if (KeyTools.isJks(prefs.keyPath)) return true
        val r = KeyTools.validate(prefs.keyPath, prefs.keyPass)
        val aliases = r.getOrNull() ?: return false
        return aliases.any { it.equals(prefs.keyAlias, ignoreCase = true) }
    }

    private suspend fun ensureKey(): Boolean {
        if (!hasSavedKey()) return createKeyAuto()
        if (keyIsValid()) return true
        val yes = askYesNo(
            "Saved key does not open",
            "The saved alias or password does not match the key file, so signing would fail. Create a new key automatically? The old file stays in the Keystore folder as a backup.",
            "Create new key"
        )
        return if (yes) createKeyAuto() else false
    }

    private fun signingValues(): Pair<Map<String, String>?, String> {
        if (!hasSavedKey()) return Pair(null, "Create your signing key first.")
        val f = File(prefs.keyPath)
        if (f.length() > 40 * 1024) return Pair(null, "Keystore file is too large for a GitHub secret (limit is 48 KB).")
        val b64 = try {
            Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
        } catch (e: Exception) {
            return Pair(null, "Cannot read keystore file: ${e.message}")
        }
        return Pair(
            mapOf(
                "KEYSTORE_BASE64" to b64,
                "KEYSTORE_PASSWORD" to prefs.keyPass,
                "KEY_ALIAS" to prefs.keyAlias,
                "KEY_PASSWORD" to (if (prefs.keyPass2.isNotEmpty()) prefs.keyPass2 else prefs.keyPass)
            ),
            ""
        )
    }

    class SecretStatus(val ok: Boolean, val present: Set<String>, val missing: List<String>, val res: ApiResult)

    suspend fun secretStatus(full: String): SecretStatus {
        val r = api.call("GET", "/repos/$full/actions/secrets?per_page=100")
        val arr = r.obj?.arr("secrets")
        if (!r.ok || arr == null) return SecretStatus(false, emptySet(), SIGN_SECRETS, r)
        val present = arr.objects().map { it.str("name") }.toSet()
        return SecretStatus(true, present, SIGN_SECRETS.filter { !present.contains(it) }, r)
    }

    private suspend fun writeSecrets(full: String, vals: Map<String, String>): String? {
        val pk = api.call("GET", "/repos/$full/actions/secrets/public-key")
        val o = pk.obj
        if (!pk.ok || o == null) return errText(pk)
        val keyId = o.str("key_id")
        val key = o.str("key")
        var i = 0
        for (n in SIGN_SECRETS) {
            i++
            busyText("Saving signing setup $i of ${SIGN_SECRETS.size}")
            val enc = KeyTools.sealSecret(key, vals[n] ?: "") ?: return "Could not encrypt the signing data on this phone."
            val r = api.call("PUT", "/repos/$full/actions/secrets/$n", jobj("encrypted_value" to enc, "key_id" to keyId))
            if (!r.ok) return errText(r)
        }
        // older versions of this app stored the key as plain (readable) repository variables: remove them
        for (n in SIGN_SECRETS) api.call("DELETE", "/repos/$full/actions/variables/$n")
        return null
    }

    /** Makes sure this repository has all 4 signing secrets (encrypted). Returns true when ready. */
    suspend fun configureSigning(full: String): Boolean {
        if (!ensureKey()) return false
        busyShow("Checking signing setup")
        val st = secretStatus(full)
        val fresh = prefs.keyVer.isNotEmpty() && prefs.synced[full] == prefs.keyVer
        if (st.ok && st.missing.isEmpty() && fresh) { busyEnd(); return true }
        val (vals, err) = signingValues()
        if (vals == null) { busyEnd(); say(err); return false }
        busyText("Configuring signing automatically")
        val e = writeSecrets(full, vals)
        busyEnd()
        if (e != null) { sayA(e); return false }
        val m = HashMap(prefs.synced)
        m[full] = prefs.keyVer
        prefs.synced = m
        sayA("Signing configured automatically")
        return true
    }

    fun startSignedRelease(full: String, branch: String) {
        if (!autoUpdateOn(full)) {
            act { if (configureSigning(full)) autoBuild(full, branch, "signed_release") }
            return
        }
        // Auto Update is ON: ask for the version and What's new
        act {
            busyShow("Reading version info")
            val cur = readUpdateJson(full, branch)
            val highest = highestVersion(cur?.version, latestPublishedVersion(full), null)
            busyEnd()
            askVersionAndNotes("build", highest, cur, true) { ver, notes, channel ->
                act {
                    if (configureSigning(full)) {
                        if (cur == null || cur.version != ver || cur.whatsNew != notes) {
                            busyShow("Saving update.json")
                            val e = writeUpdateJson(full, branch, ver, notes)
                            busyEnd()
                            if (e != null) { sayA(e); return@act }
                        }
                        autoBuild(full, branch, "signed_release", notes, ver, channel)
                    }
                }
            }
        }
    }

    // ---------------- Auto Update ----------------
    fun autoUpdateOn(full: String) = prefs.autoUpdateRepos.contains(full)

    private class UpdateJson(val version: String, val whatsNew: String)

    /** update.json in the repository root: the version name and What's new of the next release. */
    private suspend fun readUpdateJson(full: String, branch: String): UpdateJson? {
        val g = api.call("GET", "/repos/$full/contents/update.json?ref=${urlenc(branch)}", quiet = true)
        if (!g.ok) return null
        val txt = com.meernasir.githubmanager.net.b64dec((g.obj?.str("content") ?: "").replace("\n", "")) ?: return null
        return try {
            val o = JSONObject(txt)
            UpdateJson(o.optString("versionName", "1.0"), o.optString("whatsNew", ""))
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun writeUpdateJson(full: String, branch: String, version: String, notes: String): String? {
        val o = JSONObject().put("versionName", version).put("whatsNew", notes)
        val entries = JSONArray().put(jobj("path" to "update.json", "mode" to "100644", "type" to "blob", "content" to o.toString(2) + "\n"))
        return commitTree(full, branch, "Update version info: $version", entries) { busyText(it) }
    }

    fun toggleAutoUpdate(full: String, branch: String) {
        val set = HashSet(prefs.autoUpdateRepos)
        if (set.remove(full)) {
            prefs.autoUpdateRepos = set
            sayA("Auto Update is now OFF for $full. New builds will not contain the updater.")
            return
        }
        dialog = AppDialog.Info(
            "Auto Update for $full",
            "When ON, this project gets an automatic update system.\n\n" +
                "Lua script: the main Lua file gets the repository URLs and the update code, and version.txt, whatsnew.txt and ghm_files.txt are created. A new version in version.txt makes Update available appear for your users, and their files are overwritten with the ones in your repository.\n" +
                "Android app: every Signed Release build gets an update checker inside the APK.\n" +
                "NVDA add-on, Lua, Python, Java or Kotlin: use Publish Update Release (also offered right after you upload such files). The add-on or program checks GitHub itself, shows What's new and installs the new version.\n\n" +
                "What happens now: a file update.json (version and What's new) is created in the repository root, and a small kit folder .github/ghm-autoupdate is added.\n\n" +
                "How to use:\n" +
                "1. Build Signed Release APK. GitHub Manager asks for the version and What's new. Give this first APK to your users (manual install).\n" +
                "2. For the next update just build again with a higher version and new What's new.\n" +
                "3. Users see Update available when they open the app (also if the first check failed, it keeps retrying). They can also open Check for updates from the app icon long-press menu or Android App info > App settings.\n\n" +
                "Needs: public repository, Android Gradle app, Signed Release builds (an update must be signed with the same key).",
            "Turn ON", {
                act {
                    val cur = readUpdateJson(full, branch)
                    if (cur != null) {
                        enableAutoUpdate(full, branch, cur.version, false)
                    } else {
                        askText("First version", "Version name of this app, for example 1.0", "1.0") { v ->
                            act { enableAutoUpdate(full, branch, v.trim().ifEmpty { "1.0" }, true) }
                        }
                    }
                }
            },
            "Cancel", null
        )
    }

    private suspend fun enableAutoUpdate(full: String, branch: String, version: String, createJson: Boolean) {
        busyShow("Setting up Auto Update")
        var err = ensureAutoUpdateKit(full, branch)
        if (err == null && createJson) err = writeUpdateJson(full, branch, version, "First release")
        busyEnd()
        if (err != null) { sayA(err); return }
        val s = HashSet(prefs.autoUpdateRepos)
        s.add(full)
        prefs.autoUpdateRepos = s
        sayA("Auto Update is ON. update.json (version $version) is in the repository root. Now build a Signed Release APK.")
    }

    /** Writes the updater kit into .github/ghm-autoupdate of the repository (one commit), only when it is missing or old. */
    private suspend fun ensureAutoUpdateKit(full: String, branch: String): String? {
        val g = api.call("GET", "/repos/$full/contents/$KIT_DIR/VERSION?ref=${urlenc(branch)}", quiet = true)
        if (g.ok) {
            val cur = com.meernasir.githubmanager.net.b64dec((g.obj?.str("content") ?: "").replace("\n", ""))?.trim()
            if (cur == KIT_VERSION) return null
        }
        val entries = JSONArray()
        autoUpdateKitFiles().forEach { (name, text) ->
            entries.put(jobj("path" to "$KIT_DIR/$name", "mode" to "100644", "type" to "blob", "content" to text))
        }
        return commitTree(full, branch, "Add GitHub Manager Auto Update kit [skip ci]", entries) { busyText(it) }
    }

    // ---------------- update releases for non-Android projects ----------------
    /** Which kind of project this repository is, for Auto Update. */
    private fun detectUpdateKind(paths: List<String>): String? {
        val p = paths.map { it.lowercase() }
        if (p.any { it.endsWith("androidmanifest.xml") } && p.any { it.endsWith("build.gradle") || it.endsWith("build.gradle.kts") }) return "android"
        if (p.any { it.endsWith(".nvda-addon") || it.endsWith("manifest.ini") || it.endsWith("buildvars.py") || it.contains("globalplugins/") || it.contains("appmodules/") || it.contains("synthdrivers/") }) return "nvda"
        if (p.any { it.endsWith("pom.xml") || it.endsWith("build.gradle") || it.endsWith("build.gradle.kts") } && p.any { it.endsWith(".java") || it.endsWith(".kt") }) return "jvm"
        if (p.any { it.endsWith(".lua") }) return "lua"
        if (p.any { it.endsWith(".py") }) return "python"
        return null
    }

    /**
     * Publishes an update (publish = true) or only builds the file and downloads it (publish = false).
     * Lua scripts need no build: their files are updated straight from the repository.
     */
    fun startUpdateRelease(full: String, branch: String, publish: Boolean = true, kindOverride: String? = null) {
        act {
            busyShow("Scanning repository")
            val tr = api.call("GET", "/repos/$full/git/trees/${urlenc(branch)}?recursive=1")
            val tree = tr.obj?.arr("tree")
            if (!tr.ok || tree == null) {
                busyEnd()
                sayA(if (tr.code == 404 || tr.code == 409) "Repository is empty. Attach project files first." else errText(tr))
                return@act
            }
            val blobs = tree.objects().filter { it.str("type") == "blob" }
            val paths = blobs.map { it.str("path") }
            val kind = if (kindOverride == "pyexe" && paths.any { it.lowercase().endsWith(".py") }) "pyexe" else detectUpdateKind(paths)
            if (kind == null || (kindOverride == "pyexe" && kind != "pyexe")) {
                busyEnd()
                sayA(if (kindOverride == "pyexe") "No Python files found in this repository." else "No Lua, NVDA add-on, Python, Java or Kotlin project found in this repository.")
                return@act
            }
            if (kind == "android") {
                busyEnd()
                sayA("This is an Android app. Turn Auto Update ON for this repo and use Build Signed Release APK.")
                return@act
            }
            if (kind == "lua" && !publish) {
                busyEnd()
                sayA("Lua scripts need no build. Use Publish Update Release: the files are updated straight from the repository.")
                return@act
            }
            val kindName = when (kind) { "nvda" -> "NVDA add-on"; "python" -> "Python"; "pyexe" -> "Windows exe (Python)"; "lua" -> "Lua"; else -> "Java or Kotlin" }

            var luaMain: String? = null
            if (kind == "lua") {
                val luaFiles = paths.filter { it.lowercase().endsWith(".lua") }
                luaMain = luaMainCandidate(full, luaFiles)
                if (luaMain == null) {
                    busyEnd()
                    dialog = AppDialog.Chooser("Which file is your main Lua script?", luaFiles) { i ->
                        prefs.setLuaMain(full, luaFiles[i - 1])
                        startUpdateRelease(full, branch, publish)
                    }
                    return@act
                }
            }

            busyText("Reading version info")
            val cur = readUpdateJson(full, branch)
            val manifestPath = if (kind == "nvda") paths.filter { it.lowercase().endsWith("manifest.ini") }.minByOrNull { it.count { c -> c == '/' } } else null
            val manifestV = if (manifestPath != null) manifestVersion(full, branch, manifestPath) else null
            val repoVer = if (kind == "lua") readRepoText(full, branch, "version.txt")?.lineSequence()?.firstOrNull()?.trim() else null
            val highest = highestVersion(cur?.version, latestPublishedVersion(full), manifestV, repoVer)
            busyEnd()
            askVersionAndNotes(if (publish) "$kindName release" else "$kindName build", highest, cur, kind != "lua" && publish) { ver, notes, channel ->
                act {
                    if (!publish) {
                        autoRelease(full, branch, kind, ver, notes, false, "stable")
                        return@act
                    }
                    val s = HashSet(prefs.autoUpdateRepos)
                    s.add(full)
                    prefs.autoUpdateRepos = s
                    if (kind == "lua") {
                        busyShow("Publishing Lua update")
                        val e = publishLua(full, branch, blobs, luaMain ?: "main.lua", ver, notes)
                        busyEnd()
                        if (e != null) {
                            sayA(e)
                        } else {
                            sayA("Version $ver is published. Your users get it the next time the script starts: the main Lua file, version.txt and the other files are overwritten on their side.")
                            refresh()
                        }
                        return@act
                    }
                    if (cur == null || cur.version != ver || cur.whatsNew != notes) {
                        busyShow("Saving update.json")
                        val e = writeUpdateJson(full, branch, ver, notes)
                        busyEnd()
                        if (e != null) { sayA(e); return@act }
                    }
                    autoRelease(full, branch, kind, ver, notes, true, channel)
                }
            }
        }
    }

    // ---------------- Lua: update straight from the repository ----------------
    private fun luaMainCandidate(full: String, luaFiles: List<String>): String? {
        val saved = prefs.luaMain(full)
        if (saved != null && luaFiles.contains(saved)) return saved
        val repoName = full.substringAfter('/').lowercase()
        for (n in listOf("main.lua", "init.lua", "app.lua", "run.lua", "$repoName.lua")) {
            val hit = luaFiles.filter { it.substringAfterLast('/').lowercase() == n }.minByOrNull { p -> p.count { c -> c == '/' } }
            if (hit != null) return hit
        }
        return if (luaFiles.size == 1) luaFiles[0] else null
    }

    private fun luaExcluded(path: String): Boolean {
        val p = path.lowercase()
        return p.startsWith(".git") || p.endsWith(".md") || p.contains("readme") || p.contains("license") ||
            p == "version.txt" || p == "whatsnew.txt" || p == "ghm_files.txt" || p == "update.json"
    }

    private suspend fun readRepoText(full: String, branch: String, path: String): String? {
        val g = api.call("GET", "/repos/$full/contents/${encPath(path)}?ref=${urlenc(branch)}", quiet = true)
        if (!g.ok) return null
        return com.meernasir.githubmanager.net.b64dec((g.obj?.str("content") ?: "").replace("\n", ""))
    }

    /**
     * One commit that makes the repository the update source of the Lua project:
     *  - the main Lua script gets the update block (repository URLs, version, check and overwrite code),
     *  - version.txt and whatsnew.txt carry the new version and What's new,
     *  - ghm_files.txt lists every file the users' copy is overwritten with (main script first).
     * A new version number in version.txt is what makes "Update available" appear for users.
     */
    private suspend fun publishLua(full: String, branch: String, blobs: List<JSONObject>, mainPath: String, version: String, notes: String): String? {
        val item = blobs.firstOrNull { it.str("path") == mainPath } ?: return "The main script $mainPath was not found."
        val blob = api.callRetry("GET", "/repos/$full/git/blobs/${item.str("sha")}", heavy = false)
        if (!blob.ok) return errText(blob)
        val bytes = try {
            android.util.Base64.decode((blob.obj?.str("content") ?: "").replace("\n", ""), android.util.Base64.DEFAULT)
        } catch (e: Exception) {
            return "Could not read $mainPath."
        }
        val source = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            return "$mainPath is not saved as UTF-8 text, so the update block cannot be added safely. Save it as UTF-8 and try again."
        }
        val newMain = withLuaUpdateBlock(source, luaUpdateBlock(full, branch, mainPath, version))
        val others = blobs.map { it.str("path") }.filter { it != mainPath && !luaExcluded(it) }.sorted()
        val manifest = (listOf(mainPath) + others).joinToString("\n") + "\n"
        val entries = JSONArray()
        fun add(path: String, text: String, mode: String = "100644") {
            entries.put(jobj("path" to path, "mode" to mode, "type" to "blob", "content" to text))
        }
        add(mainPath, newMain, item.str("mode", "100644"))
        add("version.txt", "$version\n")
        add("whatsnew.txt", notes + "\n")
        add("ghm_files.txt", manifest)
        add("update.json", JSONObject().put("versionName", version).put("whatsNew", notes).toString(2) + "\n")
        return commitTree(full, branch, "Release $version", entries) { busyText(it) }
    }

    // ---------------- GitHub Manager updates itself ----------------
    @Suppress("DEPRECATION")
    private fun installedVersionCode(): Long = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    } catch (e: Exception) {
        0L
    }

    private fun installedVersionName(): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    /** Looks at the latest release of the update source (Settings) and offers the new version: Later or Update. */
    fun checkSelfUpdate(manual: Boolean) {
        val repo = prefs.selfUpdateRepo.trim()
        if (repo.isEmpty()) {
            if (manual) sayA("First set the update source in Settings: the repository of GitHub Manager, for example owner/name.")
            return
        }
        if (!manual) {
            val now = System.currentTimeMillis()
            if (now - prefs.selfUpdateLast < 6 * 60 * 60 * 1000L) return
            prefs.selfUpdateLast = now
        }
        act {
            ErrorLog.feature = "App update check"
            if (manual) busyShow("Checking for updates")
            val r = api.callRetry("GET", "https://github.com/$repo/releases/latest/download/update.json", heavy = false, quiet = !manual)
            if (manual) busyEnd()
            if (r.code == 404) {
                if (manual) sayA("No published release found in $repo yet.")
                return@act
            }
            val o = r.obj
            if (!r.ok || o == null) {
                if (manual) sayA(errText(r))
                return@act
            }
            val code = o.optLong("versionCode", 0)
            if (code <= installedVersionCode()) {
                if (manual) sayA("You have the newest version (${installedVersionName()}).")
                return@act
            }
            val name = o.optString("versionName", code.toString())
            val notes = o.optString("whatsNew", "").trim()
            val apk = o.optString("apk")
            val size = o.optLong("size", -1)
            val sha = o.optString("sha256", "").ifEmpty { null }
            if (apk.isEmpty()) {
                if (manual) sayA("The release has no APK file.")
                return@act
            }
            dialog = AppDialog.Info(
                "Update available",
                "Version $name is available. You have ${installedVersionName()}." + (if (notes.isNotEmpty()) "\n\nWhat's new:\n$notes" else ""),
                "Update", {
                    downloadFile(
                        DownloadRequest(
                            url = "https://github.com/$repo/releases/latest/download/" + urlenc(apk),
                            dest = File(apkDir(), "GitHubManager-$name.apk"), label = apk,
                            expectedSize = size, sha256 = sha
                        ),
                        true
                    )
                }
            )
        }
    }

    // ---------------- signing key backup ----------------
    fun backupKeyFlow() {
        if (!hasSavedKey()) { say("There is no signing key yet"); return }
        dialog = AppDialog.Info(
            "Back up the signing key",
            "The backup file holds your key and its password. Keep it private and safe. Without this key you can never update apps you already gave to users.",
            "Share backup", {
                act {
                    val src = File(prefs.keyPath)
                    if (!src.exists()) { sayA("The key file is missing"); return@act }
                    val json = JSONObject()
                        .put("v", 1)
                        .put("alias", prefs.keyAlias)
                        .put("pass", prefs.keyPass)
                        .put("pass2", prefs.keyPass2)
                        .put("file", src.name)
                        .put("keystore", com.meernasir.githubmanager.net.b64encBytes(withContext(Dispatchers.IO) { src.readBytes() }))
                    val out = File(keyDir(), "ghm-signing-key-backup.json")
                    withContext(Dispatchers.IO) { out.writeText(json.toString()) }
                    shareFile(out, "application/json")
                }
            },
            "Cancel", null
        )
    }

    fun restoreKeyBackup() {
        pickSingleFile { abs, name -> restoreKeyFromFile(abs, name) }
    }

    /** Restores the signing key from a backup file made by "Back up key and password in one file". */
    fun restoreKeyFromFile(abs: String, name: String) {
        act {
            val txt = withContext(Dispatchers.IO) { try { File(abs).readText().trimStart('\uFEFF') } catch (e: Exception) { null } }
            val o = try { if (txt == null) null else JSONObject(txt) } catch (e: Exception) { null }
            val data = o?.optString("keystore").orEmpty()
            if (o == null || data.isEmpty()) { sayA("$name is not a GitHub Manager key backup."); return@act }
            val alias = o.optString("alias")
            val pass = o.optString("pass")
            val bytes = try { Base64.decode(data, Base64.DEFAULT) } catch (e: Exception) { null }
            if (bytes == null) { sayA("The backup file is damaged."); return@act }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            val dest = File(keyDir(), "restored_$stamp.p12")
            withContext(Dispatchers.IO) { dest.writeBytes(bytes) }
            val aliases = KeyTools.validate(dest.absolutePath, pass).getOrNull()
            if (aliases == null || !aliases.contains(alias)) {
                dest.delete()
                sayA("The key in this backup could not be opened with the saved password.")
                return@act
            }
            saveKey(dest.absolutePath, alias, pass)
            val p2 = o.optString("pass2")
            if (p2.isNotEmpty()) prefs.keyPass2 = p2
            sayA("Signing key restored.")
        }
    }

    /** Sends text (for example the error log) to any app: mail, WhatsApp, notes. */
    fun shareText(text: String, title: String = "Share") {
        try {
            val i = Intent(Intent.ACTION_SEND)
            i.type = "text/plain"
            i.putExtra(Intent.EXTRA_TEXT, text)
            val c = Intent.createChooser(i, title)
            c.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(c)
        } catch (e: Exception) {
            say("Could not open share: ${e.message}")
        }
    }

    // ---------------- internet, unchanged files ----------------
    private fun hasInternet(): Boolean {
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val n = cm.activeNetwork ?: return false
            cm.getNetworkCapabilities(n)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        } catch (e: Exception) {
            true
        }
    }

    /**
     * Called when a try failed because there is no connection: waits (up to 30 minutes) until the internet is
     * back so an upload or download continues by itself. Returns true when it had to wait and the net came back.
     */
    private suspend fun waitForInternet(): Boolean {
        if (hasInternet()) return false
        val t0 = System.currentTimeMillis()
        busyText("No internet. Waiting for the connection to come back, then this continues by itself")
        while (!hasInternet()) {
            if (System.currentTimeMillis() - t0 > 30 * 60_000L) return false
            delay(2000)
        }
        delay(1500)
        return true
    }

    /** Git's own id of a file's content (the same number GitHub shows), to find files that did not change. */
    private suspend fun gitBlobSha(file: File): String = withContext(Dispatchers.IO) {
        val md = MessageDigest.getInstance("SHA-1")
        md.update(("blob " + file.length() + "\u0000").toByteArray())
        file.inputStream().use { ins ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Path to blob id for the whole branch, or null when the repository is too big to list in one answer. */
    private suspend fun remoteBlobShas(base: String, headSha: String): Map<String, String>? {
        val c = api.callRetry("GET", "$base/git/commits/$headSha", policy = uploadRetry, heavy = false, quiet = true)
        val tree = c.obj?.obj("tree")?.str("sha") ?: return null
        val t = api.callRetry("GET", "$base/git/trees/$tree?recursive=1", policy = uploadRetry, quiet = true)
        val o = t.obj ?: return null
        if (!t.ok || o.optBoolean("truncated")) return null
        val m = HashMap<String, String>()
        o.arr("tree")?.objects()?.forEach { if (it.str("type") == "blob") m[it.str("path")] = it.str("sha") }
        return m
    }

    // ---------------- versions ----------------
    private fun vparts(v: String): List<Int> = Regex("\\d+").findAll(v).map { it.value.toIntOrNull() ?: 0 }.toList()

    private fun vcmp(a: String, b: String): Int {
        val x = vparts(a)
        val y = vparts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }
            val q = y.getOrElse(i) { 0 }
            if (p != q) return p.compareTo(q)
        }
        return 0
    }

    /** Hash of the beta code of the beta being published (the code itself is never sent to GitHub). */
    private var betaHash = ""

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun nextVersion(v: String): String {
        val m = Regex("(\\d+)(?!.*\\d)").find(v) ?: return "1.0"
        val n = (m.value.toLongOrNull() ?: 0L) + 1
        return v.substring(0, m.range.first) + n + v.substring(m.range.last + 1)
    }

    private fun highestVersion(vararg v: String?): String? =
        v.filterNotNull().filter { it.isNotBlank() }.maxWithOrNull { a, b -> vcmp(a, b) }

    /** Version of the newest published GitHub Release, or null when there is none. */
    private suspend fun latestPublishedVersion(full: String): String? {
        val r = api.call("GET", "/repos/$full/releases/latest", quiet = true)
        if (!r.ok) return null
        val tag = r.obj?.str("tag_name") ?: return null
        return Regex("^v?(\\d+(?:\\.\\d+)*)").find(tag.trim())?.groupValues?.get(1)
    }

    private suspend fun manifestVersion(full: String, branch: String, path: String): String? {
        val g = api.call("GET", "/repos/$full/contents/${encPath(path)}?ref=${urlenc(branch)}", quiet = true)
        if (!g.ok) return null
        val txt = com.meernasir.githubmanager.net.b64dec((g.obj?.str("content") ?: "").replace("\n", "")) ?: return null
        return Regex("(?mi)^version\\s*=\\s*\"?([^\"\\r\\n]+)").find(txt)?.groupValues?.get(1)?.trim()
    }

    /**
     * Asks for the version (suggesting the next higher one), What's new and, when [withChannel] is true, who gets
     * it (everyone, or beta testers), then calls [onDone] with version, notes and channel.
     */
    private fun askVersionAndNotes(label: String, highest: String?, cur: UpdateJson?, withChannel: Boolean = false, onDone: (String, String, String) -> Unit) {
        val suggested = if (highest != null) nextVersion(highest) else (cur?.version ?: "1.0")
        fun askChannel(ver: String, notes: String) {
            if (!withChannel) {
                onDone(ver, notes, "stable")
                return
            }
            chooser("Who gets this version?", listOf("Everyone (stable)", "Beta testers only (they need a beta code)")) { i ->
                if (i == 2) {
                    askText("Beta code", "Only testers who type this code can receive the beta. Tell the code only to your testers. Leave it empty for a beta without a code.", prefs.lastBetaCode) { c ->
                        val code = c.trim()
                        prefs.lastBetaCode = code
                        betaHash = if (code.isEmpty()) "" else sha256Hex("ghm-beta:$code")
                        onDone(ver, notes, "beta")
                    }
                } else {
                    betaHash = ""
                    onDone(ver, notes, "stable")
                }
            }
        }
        fun askNotes(ver: String) {
            val old = if (cur != null && cur.version == ver) cur.whatsNew else ""
            askText("What's new in this version?", "Users see this when the update appears", old) { n -> askChannel(ver, n.trim()) }
        }
        val hint = if (highest != null) "Last version: $highest. Use a higher number so users get the update." else "Version name, for example 1.0"
        askText("Version of this $label", hint, suggested) { v ->
            val ver = v.trim()
            when {
                ver.isEmpty() -> { say("Please type a version") }
                highest != null && vcmp(ver, highest) <= 0 -> {
                    dialog = AppDialog.Info(
                        "Version is not higher",
                        "Version $ver is not higher than $highest. Users who already have $highest will NOT see an update. Use $suggested instead?",
                        "Use $suggested", { askNotes(suggested) },
                        "Keep $ver", { askNotes(ver) }
                    )
                }
                else -> askNotes(ver)
            }
        }
    }

    /** After files are uploaded from the phone: offer to turn on Auto Update / publish an update release. */
    private fun offerAutoUpdate(full: String, branch: String, files: List<UploadFile>) {
        val rel = files.map { it.rel.lowercase() }
        val interesting = rel.any { it.endsWith(".lua") || it.endsWith(".nvda-addon") || it.endsWith("manifest.ini") || it.endsWith(".py") }
        if (!interesting) return
        val on = autoUpdateOn(full)
        dialog = AppDialog.Info(
            if (on) "Publish update?" else "Auto Update",
            if (on) "Your files are uploaded. Publish a new update release now so your users get these changes?"
            else "Your files are uploaded. Turn on Auto Update for $full and publish a release? Users of your Lua script, NVDA add-on or Python project then get updates automatically.",
            if (on) "Publish release" else "Turn ON and publish", { startUpdateRelease(full, branch) },
            "Not now", null
        )
    }

    suspend fun autoRelease(full: String, branch: String, kind: String, version: String, notes: String, publish: Boolean = true, channel: String = "stable") =
        withForeground((if (publish) "Publishing release: " else "Building: ") + full) { ErrorLog.feature = "Release"; autoReleaseInner(full, branch, kind, version, notes, publish, channel) }

    private suspend fun autoReleaseInner(full: String, branch: String, kind: String, version: String, notes: String, publish: Boolean, channel: String) {
        val base = "/repos/$full"
        val job = currentCoroutineContext()[Job]
        busyShow("Setting repository permissions", "Stop waiting") { job?.cancel() }
        try {
            api.call("PUT", "$base/actions/permissions", jobj("enabled" to true, "allowed_actions" to "all"))
            api.call("PUT", "$base/actions/permissions/workflow", jobj("default_workflow_permissions" to "write", "can_approve_pull_request_reviews" to false))
            busyText("Preparing Auto Update")
            val kerr = ensureAutoUpdateKit(full, branch)
            if (kerr != null) { busyEnd(); sayA(kerr); return }
            busyText("Updating release workflow")
            val pr = putText(full, ".github/workflows/$WF_RELEASE", branch, buildReleaseYaml(kind, branch), "Update release workflow", null)
            if (!pr.ok) { busyEnd(); sayA(errText(pr)); return }
            val ok = runWorkflow(full, WF_RELEASE, jobj("ref" to branch, "inputs" to jobj("version" to version, "notes" to notes, "publish" to publish.toString(), "channel" to channel, "beta_hash" to (if (channel == "beta") betaHash else ""))), if (publish) "release workflow" else "build workflow")
            busyEnd()
            if (ok && publish) {
                sayA(if (channel == "beta") "Beta version $version is published. Only testers who switch beta on and type the beta code see it." else "Version $version is published. Users who already have the update checker see the update dialog when they open the app, and a notification within about an hour.")
                go(Screen.Releases(full, branch))
            } else if (ok) {
                downloadBuiltFile(full, branch)
            }
        } catch (e: CancellationException) {
            busy = null
            throw e
        }
    }

    private suspend fun latestReleaseId(full: String): Long {
        val r = api.call("GET", "/repos/$full/releases?per_page=1", quiet = true)
        return r.arr?.objects()?.firstOrNull()?.optLong("id") ?: 0L
    }

    /** Build only: the workflow saved the file in ghm_builds/ of the repository; download it to the phone. */
    private suspend fun downloadBuiltFile(full: String, branch: String) {
        val r = api.call("GET", "/repos/$full/contents/ghm_builds?ref=${urlenc(branch)}")
        val item = r.arr?.objects()?.firstOrNull { it.str("type") == "file" }
        if (!r.ok || item == null) {
            sayA("The build finished but the file was not found in the ghm_builds folder of the repository.")
            return
        }
        downloadRepoFile(full, branch, item.str("path"), item.optLong("size", -1), item.str("sha"), File(downloadDir(), item.str("name")), false)
    }

    /** Starts a workflow and waits until it succeeds. Shows the run log and returns false when it fails. */
    private suspend fun runWorkflow(full: String, wf: String, body: JSONObject, label: String): Boolean {
        val base = "/repos/$full"
        val last = api.call("GET", "$base/actions/runs?per_page=1")
        val oldId = last.obj?.arr("workflow_runs")?.objects()?.firstOrNull()?.optLong("id") ?: 0L
        busyText("Starting $label")
        var tries = 0
        while (true) {
            val d = api.call("POST", "$base/actions/workflows/$wf/dispatches", body, quiet = true)
            if (d.ok) break
            tries++
            if (tries < 8 && (d.code == 404 || d.code == 422)) {
                busyText("Waiting for GitHub to register workflow, attempt $tries")
                delay(4000)
            } else {
                busyEnd()
                ErrorLog.log("WORKFLOW START FAILED", "POST $wf dispatches", d.code, d.text.take(1500))
                sayA(errText(d))
                return false
            }
        }
        var runId = 0L
        for (n in 1..25) {
            val rr = api.call("GET", "$base/actions/runs?per_page=10&event=workflow_dispatch")
            val run = rr.obj?.arr("workflow_runs")?.objects()?.firstOrNull { it.optLong("id") > oldId && it.str("path").contains(wf) }
            if (run != null) { runId = run.optLong("id"); break }
            delay(4000)
        }
        if (runId == 0L) { busyEnd(); sayA("The $label did not start. Check the Actions screen."); return false }
        val t0 = System.currentTimeMillis()
        while (true) {
            val rr = api.call("GET", "$base/actions/runs/$runId")
            val r = rr.obj
            if (rr.ok && r != null) {
                if (r.str("status") == "completed") {
                    if (r.str("conclusion") == "success") return true
                    busyEnd()
                    showRunLog(full, runId)
                    return false
                }
                busyText("Running $label, status ${r.str("status")}, ${(System.currentTimeMillis() - t0) / 60000} minutes elapsed")
            }
            if (System.currentTimeMillis() - t0 > 3600_000L) {
                busyEnd(); sayA("Stopped waiting after one hour. Check Actions to see the status."); return false
            }
            delay(10_000)
        }
    }


    fun pickSingleFile(onPicked: (String, String) -> Unit) {
        val sds = Storage.sdCards(ctx)
        val labels = mutableListOf("GitHubManager Keystore folder", "Internal storage")
        val roots = mutableListOf(keyDir().absolutePath to "Keystore folder", "/storage/emulated/0" to "Internal storage")
        for (sd in sds) { labels.add("SD Card (${sd.name})"); roots.add(sd.path to "SD Card (${sd.name})") }
        labels.add("System file picker (no extra permission needed)")
        chooser("Select keystore location", labels) { i ->
            if (i == labels.size) {
                requestSystemSingle { uri ->
                    act {
                        val r = withContext(Dispatchers.IO) { Storage.copyUri(ctx, uri!!, keyDir()) }
                        if (r == null) say("Could not read the selected file") else onPicked(r.first.absolutePath, r.second)
                    }
                }
            } else {
                val (root, title) = roots[i - 1]
                go(Screen.Picker(false, root, title, onSingle = onPicked))
            }
        }
    }

    fun importExistingKey() {
        pickSingleFile { abs, name -> importKeyFromFile(abs, name) }
    }

    /** Asks the password (and alias) of a keystore file and saves it as the signing key. */
    fun importKeyFromFile(abs: String, name: String) {
        val isJks = KeyTools.isJks(abs)
        askText("Password of $name", "Keystore password", "", true) { p ->
            val pass = p.trim()
            if (pass.isEmpty()) { say("Password is required"); return@askText }
            fun finish(alias: String) { saveKey(abs, alias, pass); sayA("Signing key saved: $name") }
            if (isJks) {
                askText("Key alias", "Alias (example: release)", "release") { a ->
                    val alias = a.trim()
                    if (alias.isEmpty()) say("Alias is required") else finish(alias)
                }
                return@askText
            }
            val res = KeyTools.validate(abs, pass)
            val aliases = res.getOrNull()
            if (aliases == null) { sayA("Cannot open this keystore. Wrong password or unsupported file."); return@askText }
            when {
                aliases.isEmpty() -> say("This keystore has no key inside")
                aliases.size == 1 -> finish(aliases[0])
                else -> chooser("Select key alias", aliases) { k -> finish(aliases[k - 1]) }
            }
        }
    }

    fun createKeyCustom() {
        val start = {
            askText("Key alias", "Alias (example: release)", prefs.keyAlias.ifEmpty { "release" }) { a ->
                val alias = a.trim().replace(Regex("[^A-Za-z0-9._\\-]"), "")
                if (alias.isEmpty()) { say("Alias is required"); return@askText }
                askText("Choose your password", "At least 6 characters", "", true) { p ->
                    val pass = p.trim()
                    if (pass.length < 6) { say("Password must be at least 6 characters"); return@askText }
                    act { createKeyAuto(alias, pass) }
                }
            }
        }
        if (hasSavedKey()) {
            confirm(
                "Create a new key?",
                "Apps already installed with the old key cannot be updated by apps signed with a new key. The old file stays in the Keystore folder. Continue?",
                "Continue"
            ) { start() }
        } else start()
    }

    fun createKeyQuick() {
        val make = { act { createKeyAuto() } }
        if (hasSavedKey()) {
            confirm(
                "Create a new key?",
                "Apps already installed with the old key cannot be updated by apps signed with a new key. The old key file stays in the Keystore folder as a backup. Continue?",
                "Create new key"
            ) { make() }
        } else make()
    }

    fun changePasswordFlow() {
        if (!hasSavedKey()) { say("Create or pick a key first"); return }
        askText("New password", "At least 6 characters", "", true) { a ->
            val p1 = a.trim()
            if (p1.length < 6) { say("Password must be at least 6 characters"); return@askText }
            askText("Type the new password again", "Confirm password", "", true) { b ->
                if (b.trim() != p1) { say("Passwords do not match. Nothing changed."); return@askText }
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val dest = File(keyDir(), "key_$stamp.p12")
                val r = KeyTools.changePassword(prefs.keyPath, prefs.keyAlias, prefs.keyPass, p1, dest)
                val alias = r.getOrNull()
                if (alias == null) { sayA("Could not change password: ${r.exceptionOrNull()?.message}"); return@askText }
                saveKey(dest.absolutePath, alias, p1)
                sayA("Password changed. Tap Auto Setup or Build on any repository to update it there.")
            }
        }
    }

    // ---------------- build ----------------
    fun promptBuild(full: String, branch: String) {
        chooser(
            "Build or release: $full",
            listOf(
                "Build Signed Release APK (production)", "Build Debug APK (for testing)", "Build Unsigned Release APK",
                "Signing Key Setup for this repo", "My Signing Key", "View recent builds and logs",
                "Auto Update for this repo: " + (if (autoUpdateOn(full)) "ON" else "OFF") + " (tap to change)",
                "Publish Update Release (Lua script, NVDA add-on, Python, Java or Kotlin)",
                "Build add-on or Python package file only (download to phone)",
                "Build Windows .exe from Python (download to phone)"
            )
        ) { i ->
            when (i) {
                1 -> startSignedRelease(full, branch)
                2 -> act { autoBuild(full, branch, "debug") }
                3 -> act { autoBuild(full, branch, "release") }
                4 -> go(Screen.Signing(full, branch))
                5 -> go(Screen.KeyProfile)
                7 -> toggleAutoUpdate(full, branch)
                8 -> startUpdateRelease(full, branch)
                9 -> startUpdateRelease(full, branch, false)
                10 -> startUpdateRelease(full, branch, false, "pyexe")
                else -> go(Screen.Actions(full, branch))
            }
        }
    }

    fun showRunLog(full: String, runId: Long) {
        act {
            busyShow("Loading build log")
            val base = "/repos/$full"
            val jr = api.call("GET", "$base/actions/runs/$runId/jobs")
            var jid = 0L
            var jname = ""
            jr.obj?.arr("jobs")?.objects()?.forEach { j ->
                if (jid == 0L || j.str("conclusion") == "failure") { jid = j.optLong("id"); jname = j.str("name") }
            }
            if (jid == 0L) { busyEnd(); say("Could not load job log. Open the run in your browser."); return@act }
            val lr = api.call("GET", "$base/actions/jobs/$jid/logs")
            busyEnd()
            if (!lr.ok) { fail(lr); return@act }
            val lines = lr.text.replace("\r", "").split("\n")
            val tail = lines.takeLast(300)
            go(Screen.Text("Build log: $jname", "Last lines of log:\n" + tail.joinToString("\n")))
        }
    }

    suspend fun autoBuild(full: String, branch: String, mode: String, notes: String = "", version: String = "", channel: String = "stable") =
        withForeground("Building on GitHub: $full") { ErrorLog.feature = "Build APK"; autoBuildInner(full, branch, mode, notes, version, channel) }

    private suspend fun autoBuildInner(full: String, branch: String, mode: String, notes: String, version: String, channel: String) {
        val base = "/repos/$full"
        val job = currentCoroutineContext()[Job]
        busyShow("Setting repository permissions", "Stop waiting") { job?.cancel() }
        try {
            api.call("PUT", "$base/actions/permissions", jobj("enabled" to true, "allowed_actions" to "all"))
            api.call("PUT", "$base/actions/permissions/workflow", jobj("default_workflow_permissions" to "write", "can_approve_pull_request_reviews" to false))

            busyText("Scanning repository project type")
            val tr = api.call("GET", "$base/git/trees/${urlenc(branch)}?recursive=1")
            val tree = tr.obj?.arr("tree")
            if (!tr.ok || tree == null) {
                busyEnd()
                sayA(if (tr.code == 404 || tr.code == 409) "Repository is empty. Attach project files first." else errText(tr))
                return
            }
            val paths = tree.objects().filter { it.str("type") == "blob" }.map { it.str("path") }
            val info = detectProject(paths)
            if (info == null) {
                busyEnd(); sayA("No Android Gradle, Flutter, or Kivy project found in this repository."); return
            }
            var auto = false
            if (autoUpdateOn(full)) {
                when {
                    mode != "signed_release" -> say("Auto Update is only added to Signed Release builds. This build has no updater.")
                    info.kind != "gradle" -> say("Auto Update works with Android Gradle apps only. This build continues without it.")
                    paths.none { it.endsWith("AndroidManifest.xml") } -> say("No AndroidManifest.xml found in this repository, so it is not an Android app. This build continues without Auto Update.")
                    else -> auto = true
                }
            }
            if (auto) {
                busyText("Preparing Auto Update")
                val kerr = ensureAutoUpdateKit(full, branch)
                if (kerr != null) { busyEnd(); sayA(kerr); return }
            }
            val releaseBefore = if (auto) latestReleaseId(full) else 0L
            busyText("Detected ${info.kind} project. Updating build workflow")
            val yaml = buildYaml(YamlOpts(info.kind, info.dir, branch, mode, info.hasWrapper, auto))
            val pr = putText(full, ".github/workflows/$WF", branch, yaml, "Update APK build workflow", null)
            if (!pr.ok) { busyEnd(); sayA(errText(pr)); return }

            val last = api.call("GET", "$base/actions/runs?per_page=1")
            val oldId = last.obj?.arr("workflow_runs")?.objects()?.firstOrNull()?.optLong("id") ?: 0L

            busyText("Starting build workflow")
            var tries = 0
            while (true) {
                val d = api.call("POST", "$base/actions/workflows/$WF/dispatches", (if (auto) jobj("ref" to branch, "inputs" to jobj("notes" to notes, "version" to version, "channel" to channel, "beta_hash" to (if (channel == "beta") betaHash else ""))) else jobj("ref" to branch)), quiet = true)
                if (d.ok) break
                tries++
                if (tries < 8 && (d.code == 404 || d.code == 422)) {
                    busyText("Waiting for GitHub to register workflow, attempt $tries")
                    delay(4000)
                } else {
                    busyEnd()
                    ErrorLog.log("BUILD START FAILED", "POST ${WF} dispatches", d.code, d.text.take(1500))
                    sayA(errText(d)); return
                }
            }

            var runId = 0L
            for (n in 1..25) {
                val rr = api.call("GET", "$base/actions/runs?per_page=10&event=workflow_dispatch")
                val run = rr.obj?.arr("workflow_runs")?.objects()?.firstOrNull {
                    it.optLong("id") > oldId && (it.str("path").contains(WF) || it.str("name") == "Build APK")
                }
                if (run != null) { runId = run.optLong("id"); break }
                delay(4000)
            }
            if (runId == 0L) { busyEnd(); sayA("Build did not start. Check Actions screen."); return }

            val t0 = System.currentTimeMillis()
            while (true) {
                val rr = api.call("GET", "$base/actions/runs/$runId")
                val r = rr.obj
                if (rr.ok && r != null) {
                    if (r.str("status") == "completed") {
                        if (r.str("conclusion") == "success") break
                        busyEnd()
                        showRunLog(full, runId)
                        return
                    }
                    val mins = (System.currentTimeMillis() - t0) / 60000
                    busyText("Building APK, status ${r.str("status")}, $mins minutes elapsed")
                }
                if (System.currentTimeMillis() - t0 > 3600_000L) {
                    busyEnd(); sayA("Stopped waiting after one hour. Check Actions to see status."); return
                }
                delay(10_000)
            }

            busyText("Build finished. Preparing APK download")
            var apks: List<JSONObject> = emptyList()
            for (n in 1..4) {
                val lr = api.call("GET", "$base/contents/APK?ref=${urlenc(branch)}", quiet = true)
                apks = lr.arr?.objects()?.filter { it.str("type") == "file" && it.str("name").lowercase().endsWith(".apk") } ?: emptyList()
                if (apks.isNotEmpty()) break
                delay(3000)
            }
            busyEnd()
            if (apks.isEmpty()) {
                say("Build finished, but no APK was found in the APK folder.")
                go(Screen.Files(full, branch, "APK"))
                return
            }
            for ((i, apk) in apks.withIndex()) {
                val name = apk.str("name")
                announce("Downloading APK ${i + 1} of ${apks.size}: $name")
                val dest = File(apkDir(), safeName(full) + "_" + safeName(name))
                val f = runDownload(
                    DownloadRequest(
                        url = "$API$base/contents/${encPath(apk.str("path"))}?ref=${urlenc(branch)}",
                        dest = dest, label = name, accept = "application/vnd.github.raw",
                        expectedSize = apk.optLong("size", -1), gitSha = apk.str("sha"), identity = apk.str("sha"),
                        altUrl = "https://raw.githubusercontent.com/$full/${urlenc(branch)}/${encPath(apk.str("path"))}",
                        origin = ApkOrigin("repo", full, branch, apk.str("path"), 0, name)
                    )
                )
                if (f == null) {
                    go(Screen.Files(full, branch, "APK"))
                    return
                }
            }
            sayA(
                "APK downloaded to ${apkDir().absolutePath}" +
                    if (!auto) "" else if (latestReleaseId(full) != releaseBefore) ". Auto Update release was published. Users who already have the update checker get a notification within about an hour and the update dialog when they open the app."
                    else ". Auto Update could not be added to this project, so no update release was made (open the build log and look for the warning). The APK itself is fine."
            )
            go(Screen.Apks)
        } catch (e: CancellationException) {
            busy = null
            throw e
        }
    }
}

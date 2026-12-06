package com.meernasir.githubmanager

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import com.meernasir.githubmanager.build.WF
import com.meernasir.githubmanager.build.YamlOpts
import com.meernasir.githubmanager.build.buildYaml
import com.meernasir.githubmanager.build.detectProject
import com.meernasir.githubmanager.data.Prefs
import com.meernasir.githubmanager.data.Repo
import com.meernasir.githubmanager.data.Screen
import com.meernasir.githubmanager.data.Storage
import com.meernasir.githubmanager.data.UploadFile
import com.meernasir.githubmanager.net.API
import com.meernasir.githubmanager.net.ApiResult
import com.meernasir.githubmanager.net.DlResult
import com.meernasir.githubmanager.net.DownloadRequest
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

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
    private val downloader = Downloader(api.client) { prefs.token }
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

    init {
        go(if (prefs.token.isNotEmpty()) Screen.Home else Screen.Login)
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
                            val speedText = if (p.speedBps > 0) ", ${fmtSize(p.speedBps)}/s" else ""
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
                    is DlResult.Ok -> res.file
                    is DlResult.Fail -> { sayA(res.message); null }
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
                expectedSize = size, gitSha = sha, identity = sha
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
            val g = api.call("GET", "$ep?ref=${urlenc(branch)}")
            sha = if (g.ok) g.obj?.str("sha") else null
        }
        val body = jobj("message" to msg, "content" to com.meernasir.githubmanager.net.b64enc(text), "branch" to branch)
        if (!sha.isNullOrEmpty()) body.put("sha", sha)
        return api.call("PUT", ep, body)
    }

    private suspend fun commitTree(full: String, branch: String, msg: String, entries: JSONArray): String? {
        val base = "/repos/$full"
        val ref = api.call("GET", "$base/git/ref/heads/${encPath(branch)}")
        val commitSha = ref.obj?.obj("object")?.str("sha")
        if (!ref.ok || commitSha == null) return errText(ref)
        val c = api.call("GET", "$base/git/commits/$commitSha")
        val baseTree = c.obj?.obj("tree")?.str("sha")
        if (!c.ok || baseTree == null) return errText(c)
        val t = api.call("POST", "$base/git/trees", jobj("base_tree" to baseTree, "tree" to entries))
        val treeSha = t.obj?.str("sha")
        if (!t.ok || treeSha == null) return errText(t)
        val cm = api.call("POST", "$base/git/commits", jobj("message" to msg, "tree" to treeSha, "parents" to JSONArray().put(commitSha)))
        val newSha = cm.obj?.str("sha")
        if (!cm.ok || newSha == null) return errText(cm)
        val up = api.call("PATCH", "$base/git/refs/heads/${encPath(branch)}", jobj("sha" to newSha))
        if (!up.ok) return errText(up)
        return null
    }

    fun deleteFolder(full: String, branch: String, folderPath: String, parentPath: String) {
        act {
            busyShow("Scanning folder contents")
            val r = api.call("GET", "/repos/$full/git/trees/${urlenc(branch)}?recursive=1")
            busyEnd()
            val tree = r.obj?.arr("tree")
            if (!r.ok || tree == null) { fail(r); return@act }
            val prefix = "$folderPath/"
            val targets = tree.objects().filter { it.str("type") == "blob" && it.str("path").startsWith(prefix) }
            if (targets.isEmpty()) { say("Folder has no files to delete"); return@act }
            confirm("Delete folder", "Delete folder $folderPath and all ${targets.size} files inside it?", "Delete") {
                act {
                    busyShow("Deleting folder in one commit")
                    val entries = JSONArray()
                    targets.forEach { entries.put(jobj("path" to it.str("path"), "mode" to "100644", "type" to "blob", "sha" to JSONObject.NULL)) }
                    val err = commitTree(full, branch, "Delete folder $folderPath", entries)
                    busyEnd()
                    if (err != null) { sayA(err); return@act }
                    say("Folder deleted")
                    replace(Screen.Files(full, branch, parentPath))
                }
            }
        }
    }

    // ---------------- upload ----------------
    suspend fun uploadFiles(full: String, branch: String, dir: String, msg: String, files: List<UploadFile>): Boolean {
        val total = files.size
        busyShow("Preparing upload")
        val base = "/repos/$full"

        fun repoPath(f: UploadFile): String =
            ((if (dir.isNotEmpty()) "$dir/" else "") + f.rel).replace("\\", "/").trimStart('/')

        fun finish(ok: Boolean, text: String): Boolean { busyEnd(); sayA(text); return ok }

        fun prog(i: Int, f: UploadFile, sent: Long, len: Long) {
            val frac = if (len > 0) sent.toFloat() / len else 1f
            busyProgress("Uploading file $i of $total: ${f.rel}", ((i - 1) + frac) / total, "${fmtSize(sent)} of ${fmtSize(len)}")
        }

        val ref = api.call("GET", "$base/git/ref/heads/${encPath(branch)}")
        val refObj = ref.obj?.obj("object")
        if (!ref.ok || refObj == null) {
            if (ref.code == 404 || ref.code == 409) {
                // empty repository: first file creates the branch
                for ((idx, f) in files.withIndex()) {
                    val i = idx + 1
                    val rp = repoPath(f)
                    busyProgress("Uploading file $i of $total: ${f.rel}", (i - 1f) / total)
                    val g = api.call("GET", "$base/contents/${encPath(rp)}?ref=${urlenc(branch)}")
                    val sha = if (g.ok) g.obj?.str("sha") else null
                    var pre = "{\"message\":" + JSONObject.quote(msg)
                    if (i != 1) pre += ",\"branch\":" + JSONObject.quote(branch)
                    if (!sha.isNullOrEmpty()) pre += ",\"sha\":" + JSONObject.quote(sha)
                    pre += ",\"content\":\""
                    val r = api.uploadBase64("PUT", "$base/contents/${encPath(rp)}", File(f.abs), pre, "\"}") { s, l -> prog(i, f, s, l) }
                    if (!r.ok) return finish(false, "Upload failed for ${f.rel}: ${errText(r)}")
                }
                return finish(true, "$total files uploaded")
            }
            return finish(false, errText(ref))
        }

        val entries = JSONArray()
        for ((idx, f) in files.withIndex()) {
            val i = idx + 1
            busyProgress("Uploading file $i of $total: ${f.rel}", (i - 1f) / total)
            val r = api.uploadBase64("POST", "$base/git/blobs", File(f.abs), "{\"encoding\":\"base64\",\"content\":\"", "\"}") { s, l -> prog(i, f, s, l) }
            val sha = r.obj?.str("sha")
            if (r.code != 201 || sha.isNullOrEmpty()) return finish(false, "Upload failed for ${f.rel}: ${errText(r)}")
            val mode = if (f.rel.substringAfterLast("/") == "gradlew") "100755" else "100644"
            entries.put(jobj("path" to repoPath(f), "mode" to mode, "type" to "blob", "sha" to sha))
        }
        busyText("Creating commit")
        val err = commitTree(full, branch, msg, entries)
        if (err != null) return finish(false, err)
        return finish(true, "$total files uploaded in one commit")
    }

    private var pendingMulti: ((List<Uri>) -> Unit)? = null
    private var pendingSingle: ((Uri?) -> Unit)? = null
    var pickMultiTick by mutableStateOf(0)
    var pickSingleTick by mutableStateOf(0)

    fun requestSystemMulti(cb: (List<Uri>) -> Unit) { pendingMulti = cb; pickMultiTick++ }
    fun requestSystemSingle(cb: (Uri?) -> Unit) { pendingSingle = cb; pickSingleTick++ }
    fun onSystemMulti(uris: List<Uri>) { val c = pendingMulti; pendingMulti = null; if (uris.isNotEmpty()) c?.invoke(uris) }
    fun onSystemSingle(uri: Uri?) { val c = pendingSingle; pendingSingle = null; if (uri != null) c?.invoke(uri) }

    private fun commitAndUpload(full: String, branch: String, dir: String, list: List<UploadFile>, depth: Int?) {
        for (f in list) {
            if (File(f.abs).length() > 40L * 1048576) { say("${f.rel} is larger than 40 MB and cannot be uploaded."); return }
        }
        val def = "Update from GitHub Manager"
        askText("Commit message", "Commit message", def) { m ->
            val msg = m.trim().ifEmpty { def }
            if (depth != null) popTo(depth)
            act {
                uploadFiles(full, branch, dir, msg, list)
                refresh()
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
        act {
            if (configureSigning(full)) autoBuild(full, branch, "signed_release")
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
        pickSingleFile { abs, name ->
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
            "Create APK for $full",
            listOf(
                "Build Signed Release APK (production)", "Build Debug APK (for testing)", "Build Unsigned Release APK",
                "Signing Key Setup for this repo", "My Signing Key", "View recent builds and logs"
            )
        ) { i ->
            when (i) {
                1 -> startSignedRelease(full, branch)
                2 -> act { autoBuild(full, branch, "debug") }
                3 -> act { autoBuild(full, branch, "release") }
                4 -> go(Screen.Signing(full, branch))
                5 -> go(Screen.KeyProfile)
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

    suspend fun autoBuild(full: String, branch: String, mode: String) {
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
            busyText("Detected ${info.kind} project. Updating build workflow")
            val yaml = buildYaml(YamlOpts(info.kind, info.dir, branch, mode, info.hasWrapper))
            val pr = putText(full, ".github/workflows/$WF", branch, yaml, "Update APK build workflow", null)
            if (!pr.ok) { busyEnd(); sayA(errText(pr)); return }

            val last = api.call("GET", "$base/actions/runs?per_page=1")
            val oldId = last.obj?.arr("workflow_runs")?.objects()?.firstOrNull()?.optLong("id") ?: 0L

            busyText("Starting build workflow")
            var tries = 0
            while (true) {
                val d = api.call("POST", "$base/actions/workflows/$WF/dispatches", jobj("ref" to branch))
                if (d.ok) break
                tries++
                if (tries < 8 && (d.code == 404 || d.code == 422)) {
                    busyText("Waiting for GitHub to register workflow, attempt $tries")
                    delay(4000)
                } else { busyEnd(); sayA(errText(d)); return }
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
                val lr = api.call("GET", "$base/contents/APK?ref=${urlenc(branch)}")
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
                        expectedSize = apk.optLong("size", -1), gitSha = apk.str("sha"), identity = apk.str("sha")
                    )
                )
                if (f == null) {
                    go(Screen.Files(full, branch, "APK"))
                    return
                }
            }
            sayA("APK downloaded to ${apkDir().absolutePath}")
            go(Screen.Apks)
        } catch (e: CancellationException) {
            busy = null
            throw e
        }
    }
}

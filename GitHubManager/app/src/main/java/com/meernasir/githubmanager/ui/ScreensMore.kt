package com.meernasir.githubmanager.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.meernasir.githubmanager.AppVM
import com.meernasir.githubmanager.data.Screen
import com.meernasir.githubmanager.net.DownloadRequest
import com.meernasir.githubmanager.net.arr
import com.meernasir.githubmanager.net.encPath
import com.meernasir.githubmanager.net.errText
import com.meernasir.githubmanager.net.fmtSize
import com.meernasir.githubmanager.net.jobj
import com.meernasir.githubmanager.net.obj
import com.meernasir.githubmanager.net.objects
import com.meernasir.githubmanager.net.safeName
import com.meernasir.githubmanager.data.ApkOrigin
import com.meernasir.githubmanager.net.shortDate
import com.meernasir.githubmanager.net.str
import com.meernasir.githubmanager.net.urlenc
import org.json.JSONObject
import java.io.File

@Composable
fun TextScreen(vm: AppVM, s: Screen.Text) {
    AppScreen(vm, s.title, footer = {
        BarBtn("Copy All", { vm.copyText(s.text, "Text") }, BtnStyle.Primary, "Copy all text")
    }) { BigText(s.text) }
}

@Composable
fun CommitsScreen(vm: AppVM, s: Screen.Commits) {
    var list by remember { mutableStateOf<List<JSONObject>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val r = vm.api.call("GET", "/repos/${s.full}/commits?sha=${urlenc(s.branch)}&per_page=20")
        val a = r.arr
        if (!r.ok || a == null) err = errText(r) else list = a.objects()
    }
    AppScreen(vm, "Commits: ${s.full}", footer = {
        BarBtn("Refresh", { vm.replace(Screen.Commits(s.full, s.branch)) }, desc = "Refresh commits")
        BarBtn("Branches", { vm.go(Screen.Branches(s.full, s.branch)) }, desc = "Switch branch")
        BarBtn("Home", { vm.goHome() }, desc = "Go to Home")
    }) {
        Label("Branch: ${s.branch}", 14, true)
        Heading(if (list != null) "${list!!.size} recent commits" else "Recent commits")
        err?.let { Label(it) }
        if (list == null && err == null) Label("Loading...")
        if (list?.isEmpty() == true) Label("No commits found on this branch.")
        for (c in list ?: emptyList()) {
            val sha = c.str("sha")
            val shortSha = sha.take(7)
            val cm = c.obj("commit")
            val fullMsg = cm?.str("message", "No message") ?: "No message"
            val firstLine = fullMsg.lineSequence().firstOrNull() ?: fullMsg
            val author = cm?.obj("author")?.str("name") ?: c.obj("author")?.str("login") ?: "Unknown"
            val date = shortDate(cm?.obj("author")?.str("date"))
            RowBtn("$firstLine, by $author, $date", {
                vm.chooser("Commit $shortSha", listOf("View commit details and files", "Copy commit SHA", "Copy commit message", "Open on GitHub")) { k ->
                    when (k) {
                        1 -> vm.act {
                            vm.busyShow("Please wait")
                            val r = vm.api.call("GET", "/repos/${s.full}/commits/$sha")
                            vm.busyEnd()
                            val d = r.obj
                            if (!r.ok || d == null) { vm.fail(r); return@act }
                            val out = ArrayList<String>()
                            out.add("Commit: $sha"); out.add("Author: $author")
                            out.add("Date: ${cm?.obj("author")?.str("date") ?: ""}")
                            out.add(""); out.add("Message:"); out.add(fullMsg); out.add("")
                            d.obj("stats")?.let { out.add("Changes: +${it.optInt("additions")} / -${it.optInt("deletions")}") }
                            val files = d.arr("files")?.objects() ?: emptyList()
                            if (files.isNotEmpty()) {
                                out.add(""); out.add("Changed files (${files.size}):")
                                files.forEach { f -> out.add("- ${f.str("status", "modified")}: ${f.str("filename")}") }
                            }
                            vm.go(Screen.Text("Commit $shortSha", out.joinToString("\n")))
                        }
                        2 -> vm.copyText(sha, "Commit SHA")
                        3 -> vm.copyText(fullMsg, "Commit message")
                        else -> c.str("html_url").takeIf { it.isNotEmpty() }?.let { vm.openUrl(it) }
                    }
                }
            })
        }
    }
}

@Composable
fun NewReleaseScreen(vm: AppVM, s: Screen.NewRelease) {
    var tag by remember { mutableStateOf("v1.0.0") }
    var name by remember { mutableStateOf("Release v1.0.0") }
    var body by remember { mutableStateOf("") }
    var pre by remember { mutableStateOf(false) }
    AppScreen(vm, "New release: ${s.full}", footer = {
        BarBtn("Publish", {
            val t = tag.trim()
            if (t.isEmpty()) { vm.say("Tag version is required"); return@BarBtn }
            vm.act {
                vm.busyShow("Please wait")
                val r = vm.api.call(
                    "POST", "/repos/${s.full}/releases",
                    jobj("tag_name" to t, "target_commitish" to s.branch, "name" to name.trim().ifEmpty { t }, "body" to body, "prerelease" to pre)
                )
                vm.busyEnd()
                if (!r.ok) { vm.fail(r); return@act }
                vm.say("Release published: $t")
                vm.popReplace(Screen.Releases(s.full, s.branch))
            }
        }, BtnStyle.Primary, "Publish release")
    }) {
        Label("Target branch: ${s.branch}", 14, true)
        Field("Tag version (example: v1.0.0)", tag, { tag = it })
        Field("Release title", name, { name = it })
        Field("Release notes", body, { body = it }, FieldKind.Multi)
        CheckRow("Mark as pre-release", pre) { pre = it }
    }
}

@Composable
fun ReleasesScreen(vm: AppVM, s: Screen.Releases) {
    var list by remember { mutableStateOf<List<JSONObject>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val r = vm.api.call("GET", "/repos/${s.full}/releases?per_page=20")
        val a = r.arr
        if (!r.ok || a == null) err = errText(r) else list = a.objects()
    }
    AppScreen(vm, "Releases: ${s.full}", footer = {
        BarBtn("New", { vm.go(Screen.NewRelease(s.full, s.branch)) }, BtnStyle.Primary, "Create new release")
        BarBtn("Refresh", { vm.replace(Screen.Releases(s.full, s.branch)) }, desc = "Refresh releases")
        BarBtn("Home", { vm.goHome() }, desc = "Go to Home")
    }) {
        Heading(if (list != null) "${list!!.size} releases" else "Releases")
        err?.let { Label(it) }
        if (list == null && err == null) Label("Loading...")
        if (list?.isEmpty() == true) Label("No releases yet. Tap New below to publish one.")
        for (rel in list ?: emptyList()) {
            val tag = rel.str("tag_name", "tag")
            val rname = rel.str("name").ifEmpty { tag }
            val assets = rel.arr("assets")?.objects() ?: emptyList()
            val pre = if (rel.optBoolean("prerelease")) "beta, " else ""
            RowBtn("$pre$rname, tag $tag, ${assets.size} assets, ${shortDate(rel.str("published_at").ifEmpty { rel.str("created_at") })}", {
                val opts = ArrayList<String>()
                val actions = ArrayList<() -> Unit>()
                for (a in assets) {
                    val aname = a.str("name", "file")
                    val isApk = aname.lowercase().endsWith(".apk")
                    val size = a.optLong("size", -1)
                    opts.add((if (isApk) "Download APK: " else "Download: ") + aname + " (" + fmtSize(size.coerceAtLeast(0)) + ")")
                    actions.add {
                        val dest = if (isApk) File(vm.apkDir(), safeName(s.full) + "_" + safeName(aname))
                        else File(vm.downloadDir(), safeName(s.full) + "/" + safeName(aname))
                        val digest = a.str("digest")
                        vm.downloadFile(
                            DownloadRequest(
                                url = a.str("url"), dest = dest, label = aname, accept = "application/octet-stream",
                                altUrl = a.str("browser_download_url").ifEmpty { null },
                                expectedSize = size,
                                sha256 = if (digest.startsWith("sha256:")) digest.removePrefix("sha256:") else null,
                                identity = a.optLong("id").toString() + ":" + size,
                                origin = if (isApk) ApkOrigin("release", s.full, "", "", a.optLong("id"), aname) else null
                            ),
                            isApk
                        )
                    }
                }
                opts.add("View release notes")
                actions.add { vm.go(Screen.Text("Release $tag", rname + "\n\n" + rel.str("body").ifEmpty { "No release notes." })) }
                opts.add("Edit release notes")
                actions.add {
                    vm.askText("Release notes for $tag", "What's new", rel.str("body")) { t ->
                        vm.act {
                            vm.busyShow("Please wait")
                            val r = vm.api.callRetry("PATCH", "/repos/${s.full}/releases/${rel.optLong("id")}", jobj("body" to t), heavy = false)
                            vm.busyEnd()
                            if (!r.ok) { vm.fail(r); return@act }
                            vm.say("Release notes saved")
                            vm.replace(Screen.Releases(s.full, s.branch))
                        }
                    }
                }
                for (a in assets) {
                    val an = a.str("name", "file")
                    opts.add("Delete file from release: $an")
                    actions.add {
                        vm.confirm("Delete file", "Delete $an from release $tag?", "Delete") {
                            vm.act {
                                vm.busyShow("Please wait")
                                val r = vm.api.callRetry("DELETE", "/repos/${s.full}/releases/assets/${a.optLong("id")}", heavy = false)
                                vm.busyEnd()
                                if (!r.ok) { vm.fail(r); return@act }
                                vm.say("File deleted")
                                vm.replace(Screen.Releases(s.full, s.branch))
                            }
                        }
                    }
                }
                opts.add(if (rel.optBoolean("prerelease")) "Make this a normal release (everyone gets it)" else "Mark as beta (pre-release)")
                actions.add {
                    vm.act {
                        vm.busyShow("Please wait")
                        val r = vm.api.callRetry("PATCH", "/repos/${s.full}/releases/${rel.optLong("id")}", jobj("prerelease" to !rel.optBoolean("prerelease")), heavy = false)
                        vm.busyEnd()
                        if (!r.ok) { vm.fail(r); return@act }
                        vm.say("Release updated")
                        vm.replace(Screen.Releases(s.full, s.branch))
                    }
                }
                opts.add("Copy release URL")
                actions.add { vm.copyText(rel.str("html_url").ifEmpty { "https://github.com/${s.full}/releases/tag/$tag" }, "Release URL") }
                opts.add("Delete release")
                actions.add {
                    vm.confirm("Delete release", "Delete release $tag?", "Delete") {
                        vm.act {
                            vm.busyShow("Please wait")
                            val r = vm.api.call("DELETE", "/repos/${s.full}/releases/${rel.optLong("id")}")
                            vm.busyEnd()
                            if (!r.ok) { vm.fail(r); return@act }
                            vm.say("Release deleted")
                            vm.replace(Screen.Releases(s.full, s.branch))
                        }
                    }
                }
                vm.chooser(rname, opts) { k -> actions[k - 1]() }
            })
        }
    }
}

@Composable
fun BranchesScreen(vm: AppVM, s: Screen.Branches) {
    var list by remember { mutableStateOf<List<JSONObject>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        val r = vm.api.call("GET", "/repos/${s.full}/branches?per_page=100")
        val a = r.arr
        if (!r.ok || a == null) err = errText(r) else list = a.objects()
    }
    AppScreen(vm, "Branches: ${s.full}", footer = {
        BarBtn("New Branch", {
            vm.askText("New branch name from ${s.current}", "feature-name") { n ->
                val nb = n.trim().replace(Regex("\\s+"), "-")
                if (nb.isEmpty()) return@askText
                vm.act {
                    vm.busyShow("Please wait")
                    val ref = vm.api.call("GET", "/repos/${s.full}/git/ref/heads/${encPath(s.current)}")
                    val sha = ref.obj?.obj("object")?.str("sha")
                    if (!ref.ok || sha == null) { vm.busyEnd(); vm.fail(ref); return@act }
                    val r = vm.api.call("POST", "/repos/${s.full}/git/refs", jobj("ref" to "refs/heads/$nb", "sha" to sha))
                    vm.busyEnd()
                    if (!r.ok) { vm.fail(r); return@act }
                    vm.say("Branch created: $nb")
                    vm.popReplace(Screen.Files(s.full, nb, ""))
                }
            }
        }, BtnStyle.Primary, "Create new branch")
        BarBtn("Refresh", { vm.replace(Screen.Branches(s.full, s.current)) }, desc = "Refresh branches")
    }) {
        Heading("Select a branch")
        err?.let { Label(it) }
        if (list == null && err == null) Label("Loading...")
        if (list?.isEmpty() == true) Label("No branches found. Repository may be empty.")
        for (b in list ?: emptyList()) {
            val name = b.str("name")
            RowBtn(name + if (name == s.current) " (current)" else "", { vm.popReplace(Screen.Files(s.full, name, "")) })
        }
    }
}

@Composable
fun CollabsScreen(vm: AppVM, s: Screen.Collabs) {
    var priv by remember { mutableStateOf<Boolean?>(null) }
    var collabs by remember { mutableStateOf<List<JSONObject>?>(null) }
    var invites by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var err by remember { mutableStateOf<String?>(null) }
    val full = s.full
    val reload = { vm.replace(Screen.Collabs(full)) }
    LaunchedEffect(Unit) {
        val rr = vm.api.call("GET", "/repos/$full")
        rr.obj?.let { priv = it.optBoolean("private") }
        val r = vm.api.call("GET", "/repos/$full/collaborators?per_page=100")
        val a = r.arr
        if (!r.ok || a == null) { err = errText(r); return@LaunchedEffect }
        collabs = a.objects()
        val ir = vm.api.call("GET", "/repos/$full/invitations")
        invites = ir.arr?.objects() ?: emptyList()
    }
    AppScreen(vm, "Permissions: $full", footer = {
        BarBtn("Add User", { vm.addCollab(full, reload, false) }, BtnStyle.Primary, "Share repository with username")
        BarBtn("Refresh", { reload() }, desc = "Refresh permissions")
    }) {
        priv?.let { isPriv ->
            FullBtn("Visibility: " + (if (isPriv) "Private" else "Public") + ", tap to switch", {
                vm.act {
                    val r = vm.api.call("PATCH", "/repos/$full", jobj("private" to !isPriv))
                    if (!r.ok) { vm.fail(r); return@act }
                    vm.repos = null
                    vm.say("Visibility changed")
                    reload()
                }
            })
        }
        Heading("People with access")
        err?.let { Label(it) }
        if (collabs == null && err == null) Label("Loading...")
        for (u in collabs ?: emptyList()) {
            val login = u.str("login")
            RowBtn("$login, ${u.str("role_name", "member")}", {
                if (login == vm.user) { vm.say("This is your own account"); return@RowBtn }
                vm.chooser(login, listOf("Change permission", "Remove access")) { i ->
                    if (i == 1) {
                        val perms = listOf("pull", "triage", "push", "maintain", "admin")
                        vm.chooser("Permission for $login", listOf("Read only", "Triage", "Write", "Maintain", "Admin")) { k ->
                            vm.act {
                                val r = vm.api.call("PUT", "/repos/$full/collaborators/${urlenc(login)}", jobj("permission" to perms[k - 1]))
                                if (!r.ok) { vm.fail(r); return@act }
                                vm.say("Permission updated"); reload()
                            }
                        }
                    } else {
                        vm.confirm("Remove collaborator", "Remove $login from this repository?", "Remove") {
                            vm.act {
                                val r = vm.api.call("DELETE", "/repos/$full/collaborators/${urlenc(login)}")
                                if (!r.ok) { vm.fail(r); return@act }
                                vm.say("Collaborator removed"); reload()
                            }
                        }
                    }
                }
            })
        }
        if (invites.isNotEmpty()) Heading("Pending invitations")
        for (inv in invites) {
            val who = inv.obj("invitee")?.str("login") ?: "user"
            RowBtn("$who, ${inv.str("permissions")}, tap to cancel", {
                vm.confirm("Cancel invitation", "Cancel invitation for $who?", "Cancel invitation") {
                    vm.act {
                        val r = vm.api.call("DELETE", "/repos/$full/invitations/${inv.optLong("id")}")
                        if (!r.ok) { vm.fail(r); return@act }
                        vm.say("Invitation cancelled"); reload()
                    }
                }
            })
        }
    }
}

@Composable
fun ActionsScreen(vm: AppVM, s: Screen.Actions) {
    var runs by remember { mutableStateOf<List<JSONObject>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val full = s.full
    val branch = s.branch
    LaunchedEffect(Unit) {
        val r = vm.api.call("GET", "/repos/$full/actions/runs?per_page=15")
        val a = r.obj?.arr("workflow_runs")
        if (!r.ok || a == null) err = errText(r) else runs = a.objects()
    }
    AppScreen(vm, "Actions: $full", footer = {
        BarBtn("Build", { vm.promptBuild(full, branch) }, BtnStyle.Primary, "Start new APK build")
        BarBtn("Refresh", { vm.replace(Screen.Actions(full, branch)) }, desc = "Refresh builds")
        BarBtn("APKs", { vm.go(Screen.Files(full, branch, "APK")) }, desc = "Open APK folder")
    }) {
        Heading(if (runs != null) "${runs!!.size} recent builds" else "Recent builds")
        err?.let { Label(it) }
        if (runs == null && err == null) Label("Loading...")
        if (runs?.isEmpty() == true) Label("No workflow runs yet. Tap Build below to start one.")
        for (r in runs ?: emptyList()) {
            val completed = r.str("status") == "completed"
            val st = if (completed) r.str("conclusion", "completed") else r.str("status", "running")
            val id = r.optLong("id")
            RowBtn("${r.str("name", "Workflow")}, $st, branch ${r.str("head_branch", branch)}, ${shortDate(r.str("created_at"))}", {
                val opts = if (!completed) listOf("Refresh status", "Cancel this build", "Open in browser")
                else listOf("View build log", "Re-run this build", "Open APK folder", "Open in browser")
                vm.chooser("${r.str("name", "Build")} ($st)", opts) { k ->
                    val url = r.str("html_url")
                    if (!completed) {
                        when (k) {
                            1 -> vm.replace(Screen.Actions(full, branch))
                            2 -> vm.act {
                                val x = vm.api.call("POST", "/repos/$full/actions/runs/$id/cancel", JSONObject())
                                if (!x.ok) { vm.fail(x); return@act }
                                vm.say("Cancel requested"); vm.replace(Screen.Actions(full, branch))
                            }
                            else -> if (url.isNotEmpty()) vm.openUrl(url)
                        }
                    } else {
                        when (k) {
                            1 -> vm.showRunLog(full, id)
                            2 -> vm.act {
                                val x = vm.api.call("POST", "/repos/$full/actions/runs/$id/rerun", JSONObject())
                                if (!x.ok) { vm.fail(x); return@act }
                                vm.say("Re-run started"); vm.replace(Screen.Actions(full, branch))
                            }
                            3 -> vm.go(Screen.Files(full, r.str("head_branch", branch), "APK"))
                            else -> if (url.isNotEmpty()) vm.openUrl(url)
                        }
                    }
                }
            })
        }
    }
}

@Composable
fun ApksScreen(vm: AppVM) {
    val dir = vm.apkDir()
    val all = (dir.listFiles() ?: emptyArray()).filter { it.isFile }
    val apks = all.filter { it.name.lowercase().endsWith(".apk") }.sortedByDescending { it.lastModified() }
    val partials = all.filter { it.name.endsWith(".part") }
    AppScreen(vm, "My APKs", footer = {
        BarBtn("GitHub APKs", {
            vm.pickRepo("Open APK folder of repository") { vm.go(Screen.Files(it.fullName, it.defaultBranch, "APK")) }
        }, BtnStyle.Primary, "Open APK folder on GitHub")
        BarBtn("Refresh", { vm.replace(Screen.Apks) }, desc = "Refresh APK list")
    }) {
        Label("Folder: ${dir.absolutePath}", 14)
        Heading("${apks.size} APK files")
        if (apks.isEmpty()) Label("No APK saved yet. Use Build APK on a repository to build and download one automatically.")
        for (f in apks) {
            RowBtn("${f.name}, ${fmtSize(f.length())}", {
                vm.chooser(f.name, listOf("Install APK", "Share APK", "Rename APK", "Copy file path", "Delete APK")) { i ->
                    when (i) {
                        1 -> vm.installApk(f)
                        2 -> vm.shareFile(f)
                        3 -> vm.renameApkFlow(f)
                        4 -> vm.copyText(f.absolutePath, "File path")
                        else -> vm.confirm("Delete APK", "Delete ${f.name} from your phone?", "Delete") {
                            f.delete(); vm.say("APK deleted"); vm.replace(Screen.Apks)
                        }
                    }
                }
            })
        }
        if (partials.isNotEmpty()) {
            Heading("Unfinished downloads")
            Label("Download the same file again and it continues from where it stopped.", 14)
            for (p in partials) {
                RowBtn("${p.name.removeSuffix(".part")}, ${fmtSize(p.length())} saved so far", {
                    vm.confirm("Delete unfinished download", "Delete the partial file ${p.name}?", "Delete") {
                        p.delete(); File(p.path + ".meta").delete(); vm.replace(Screen.Apks)
                    }
                })
            }
        }
    }
}

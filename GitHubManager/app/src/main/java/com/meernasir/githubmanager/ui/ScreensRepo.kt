package com.meernasir.githubmanager.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.meernasir.githubmanager.AppVM
import com.meernasir.githubmanager.data.Screen
import com.meernasir.githubmanager.net.arr
import com.meernasir.githubmanager.net.b64dec
import com.meernasir.githubmanager.net.encPath
import com.meernasir.githubmanager.net.errText
import com.meernasir.githubmanager.net.fmtSize
import com.meernasir.githubmanager.net.jobj
import com.meernasir.githubmanager.net.objects
import com.meernasir.githubmanager.net.safeName
import com.meernasir.githubmanager.net.str
import com.meernasir.githubmanager.net.urlenc
import org.json.JSONObject
import java.io.File

const val TOKEN_URL =
    "https://github.com/settings/tokens/new?scopes=repo,workflow,delete_repo,read:user,read:org&description=GitHub+Manager+App"

@Composable
fun LoginScreen(vm: AppVM) {
    var tok by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(false) }
    AppScreen(
        vm, "Login to GitHub", noBack = vm.prefs.token.isEmpty(),
        footer = {
            BarBtn("Easy Login", { vm.go(Screen.WebLogin) }, BtnStyle.Primary, "Open built-in automatic login helper")
            BarBtn("Browser", { vm.openUrl(TOKEN_URL) }, desc = "Open GitHub token page in browser")
            BarBtn("Paste", {
                val clip = vm.readClipboard().trim()
                if (clip.isEmpty()) vm.say("Clipboard is empty") else { tok = clip; vm.announce("Token pasted") }
            }, desc = "Paste token from clipboard")
            BarBtn("Login", {
                val t = tok.trim()
                if (t.isEmpty()) vm.say("Paste your token or tap Easy Login first") else vm.doLogin(t)
            }, BtnStyle.Primary, "Login with pasted token")
        }
    ) {
        Label(
            "Easy One-Tap Login:\n" +
                "1. Tap Easy Login below and sign in to GitHub.\n" +
                "2. Safe required permissions and No expiration are selected automatically.\n" +
                "3. Tap Auto Login in the bottom bar to generate your token and sign in automatically.\n\n" +
                "Or paste an existing token below."
        )
        Field("Personal access token", tok, { tok = it }, FieldKind.Pass, shown)
        FullBtn(if (shown) "Hide token (currently visible)" else "Show token (currently hidden)", {
            shown = !shown
            vm.announce(if (shown) "Token visible" else "Token hidden")
        })
        Label("Only safe required permissions (repo, workflow, delete_repo, read:user, read:org) are used. Your token stays on your device.", 14)
    }
}

@Composable
fun HomeScreen(vm: AppVM) {
    LaunchedEffect(Unit) { if (vm.repos == null) vm.act { vm.loadReposNow() } }
    val q = vm.query.trim().lowercase()
    val pins = vm.pins
    val filtered = (vm.repos ?: emptyList())
        .filter { q.isEmpty() || it.fullName.lowercase().contains(q) || it.description.lowercase().contains(q) }
        .sortedWith(
            compareByDescending<com.meernasir.githubmanager.data.Repo> { pins.contains(it.fullName) }
                .let { c ->
                    if (vm.sort == "name") c.thenBy { it.fullName.lowercase() } else c.thenByDescending { it.pushedAt }
                }
        )
    AppScreen(
        vm, "GitHub Manager", noBack = true,
        footer = {
            BarBtn("New Repo", { vm.go(Screen.NewRepo) }, BtnStyle.Primary, "Create new repository")
            BarBtn("Build APK", {
                vm.pickRepo("Select repository to build APK") { vm.promptBuild(it.fullName, it.defaultBranch) }
            }, BtnStyle.Primary, "Create APK from repository")
            BarBtn("APKs", { vm.go(Screen.Apks) }, desc = "Open My APKs folder")
            BarBtn("Settings", { vm.go(Screen.Settings) }, desc = "Open Settings")
        }
    ) {
        Field("Search repositories", vm.query, { vm.query = it })
        ButtonRow {
            BarBtn("Clear", { vm.query = ""; vm.announce("Search cleared") }, desc = "Clear search")
            BarBtn("Sort", { vm.toggleSort() }, desc = "Change repository sort order")
            BarBtn("Refresh", { vm.reloadRepos { vm.announce("Repositories loaded") } }, desc = "Refresh repositories from GitHub")
        }
        Heading("${filtered.size} repositories, " + if (vm.sort == "name") "sorted by name" else "sorted by recent")
        for (r in filtered) {
            ActionRow(
                vm.repoLine(r),
                { vm.go(Screen.Files(r.fullName, r.defaultBranch, "")) },
                { vm.repoMenu(r) },
                "Options for ${r.fullName}",
                { vm.repoMenu(r) }
            )
        }
        if (filtered.isEmpty()) Label(if (vm.repos == null) "Loading..." else "No matching repositories found.")
    }
}

@Composable
fun NewRepoScreen(vm: AppVM) {
    var name by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    var priv by remember { mutableStateOf(true) }
    var readme by remember { mutableStateOf(true) }
    AppScreen(vm, "Create repository", footer = {
        BarBtn("Create", {
            val n = name.trim()
            if (n.isEmpty()) { vm.say("Repository name is required"); return@BarBtn }
            vm.act {
                vm.busyShow("Please wait")
                val r = vm.api.call("POST", "/user/repos", jobj("name" to n, "description" to desc.trim(), "private" to priv, "auto_init" to readme))
                vm.busyEnd()
                val o = r.obj
                if (!r.ok || o == null) { vm.fail(r); return@act }
                vm.repos = null
                vm.say("Repository created: ${o.str("full_name")}")
                vm.popReplace(Screen.Files(o.str("full_name"), o.str("default_branch", "main"), ""))
            }
        }, BtnStyle.Primary, "Create repository")
    }) {
        Field("Repository name (required)", name, { name = it })
        Field("Description (optional)", desc, { desc = it })
        CheckRow("Private repository (recommended)", priv) { priv = it }
        CheckRow("Add a README file", readme) { readme = it }
    }
}

@Composable
fun EditRepoScreen(vm: AppVM, s: Screen.EditRepo) {
    val r = s.repo
    var name by remember { mutableStateOf(r.name) }
    var desc by remember { mutableStateOf(r.description) }
    var priv by remember { mutableStateOf(r.isPrivate) }
    AppScreen(vm, "Edit repository: ${r.fullName}", footer = {
        BarBtn("Save", {
            if (name.trim().isEmpty()) { vm.say("Repository name is required"); return@BarBtn }
            vm.act {
                vm.busyShow("Please wait")
                val res = vm.api.call("PATCH", "/repos/${r.fullName}", jobj("name" to name.trim(), "description" to desc.trim(), "private" to priv))
                vm.busyEnd()
                if (!res.ok) { vm.fail(res); return@act }
                vm.repos = null
                vm.say("Repository updated")
                vm.onBack()
            }
        }, BtnStyle.Primary, "Save repository changes")
    }) {
        Field("Repository name", name, { name = it })
        Field("Description", desc, { desc = it })
        CheckRow("Private repository", priv) { priv = it }
    }
}

@Composable
fun FilesScreen(vm: AppVM, s: Screen.Files) {
    var items by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var message by remember { mutableStateOf<String?>("Loading...") }
    var filter by remember { mutableStateOf("") }
    val full = s.full
    val branch = s.branch
    val path = s.path

    LaunchedEffect(Unit) {
        val r = vm.api.call("GET", "/repos/$full/contents/${encPath(path)}?ref=${urlenc(branch)}", quiet = true)
        if (!r.ok && r.code != 404) {
            com.meernasir.githubmanager.net.ErrorLog.log("GITHUB API ERROR", "GET contents/$path", r.code, r.text.take(1500))
        }
        if (!r.ok) {
            message = if (r.code == 404) {
                if (path == "APK") "No APK folder yet. Tap Build below first." else "Empty folder. Use Attach or More below to add files."
            } else {
                vm.fail(r); errText(r)
            }
            return@LaunchedEffect
        }
        val arr = r.arr
        if (arr == null) { message = "This path points to a single file."; return@LaunchedEffect }
        items = arr.objects().sortedWith(compareBy({ it.str("type") != "dir" }, { it.str("name").lowercase() }))
        message = null
    }

    AppScreen(
        vm, full + if (path.isNotEmpty()) "/$path" else "",
        footer = {
            BarBtn("Attach", { vm.attach(full, branch, path) }, BtnStyle.Primary, "Attach files or folders")
            BarBtn("Build", { vm.promptBuild(full, branch) }, BtnStyle.Primary, "Create APK or view builds")
            BarBtn("Actions", { vm.go(Screen.Actions(full, branch)) }, desc = "Open Actions and build logs")
            BarBtn("More", {
                val opts = mutableListOf(
                    "New file", "New folder", "Signing Key Setup for this repo", "My Signing Key", "APK folder",
                    "Commits history", "Releases", "Branches", "Permissions and sharing", "Download repository ZIP", "Copy repository URL"
                )
                val handlers = mutableListOf<() -> Unit>(
                    { vm.go(Screen.NewFile(full, branch, path)) },
                    {
                        vm.askText("New folder name", "folder-name") { n ->
                            val name = n.trim().trim('/')
                            if (name.isEmpty()) return@askText
                            val p = (if (path.isNotEmpty()) "$path/" else "") + name + "/.gitkeep"
                            vm.act {
                                vm.busyShow("Saving file")
                                val res = vm.putText(full, p, branch, "", "Create folder $name", null)
                                vm.busyEnd()
                                if (!res.ok) { vm.fail(res); return@act }
                                vm.say("Folder created")
                                vm.replace(Screen.Files(full, branch, path))
                            }
                        }
                    },
                    { vm.go(Screen.Signing(full, branch)) },
                    { vm.go(Screen.KeyProfile) },
                    { vm.go(Screen.Files(full, branch, "APK")) },
                    { vm.go(Screen.Commits(full, branch)) },
                    { vm.go(Screen.Releases(full, branch)) },
                    { vm.go(Screen.Branches(full, branch)) },
                    { vm.go(Screen.Collabs(full)) },
                    { vm.downloadZip(full, branch) },
                    { vm.copyText("https://github.com/$full", "Repository URL") }
                )
                if (path.isNotEmpty()) {
                    opts.add("Go to repository root"); handlers.add { vm.go(Screen.Files(full, branch, "")) }
                }
                opts.add("Go to Home"); handlers.add { vm.goHome() }
                vm.chooser("Repository options", opts) { k -> handlers[k - 1]() }
            }, desc = "More repository options")
        }
    ) {
        Label("Branch: $branch", 14, true)
        if (path == "APK") Label("Tap an APK to download or install. Saved in: ${vm.apkDir().absolutePath}", 14)
        Field("Filter files in this folder", filter, { filter = it })
        val q = filter.trim().lowercase()
        val shown = items.filter { q.isEmpty() || it.str("name").lowercase().contains(q) }
        Heading("Contents, ${shown.size} items")
        message?.let { Label(it) }
        for (it in shown) {
            val name = it.str("name")
            val p = it.str("path")
            val sha = it.str("sha")
            if (it.str("type") == "dir") {
                ActionRow(
                    "Folder, $name", { vm.go(Screen.Files(full, branch, p)) }, null, "Options for folder $name",
                    {
                        vm.chooser("Folder: $name", listOf("Open folder", "Copy path", "Delete folder")) { k ->
                            when (k) {
                                1 -> vm.go(Screen.Files(full, branch, p))
                                2 -> vm.copyText(p, "Folder path")
                                else -> vm.deleteFolder(full, branch, p, path)
                            }
                        }
                    }
                )
            } else {
                val size = it.optLong("size", -1)
                val isApk = name.lowercase().endsWith(".apk")
                RowBtn("$name, ${fmtSize(size.coerceAtLeast(0))}", {
                    val opts = if (isApk) listOf("Download and install", "Download to phone", "Copy raw URL", "Copy path", "Delete file")
                    else listOf("View or edit file", "Download to phone", "Copy raw URL", "Copy path", "Delete file")
                    val rawUrl = "https://raw.githubusercontent.com/$full/${urlenc(branch)}/${encPath(p)}"
                    vm.chooser(name, opts) { i ->
                        val dest = if (isApk) File(vm.apkDir(), safeName(full) + "_" + safeName(name))
                        else File(vm.downloadDir(), safeName(full) + "/" + safeName(name))
                        when (i) {
                            1 -> if (isApk) vm.downloadRepoFile(full, branch, p, size, sha, dest, true) else vm.go(Screen.ViewFile(full, branch, p))
                            2 -> vm.downloadRepoFile(full, branch, p, size, sha, dest, false)
                            3 -> vm.copyText(rawUrl, "Raw URL")
                            4 -> vm.copyText(p, "File path")
                            else -> vm.confirm("Delete file", "Delete $p?", "Delete") {
                                vm.act {
                                    vm.busyShow("Please wait")
                                    val r = vm.api.callRetry("DELETE", "/repos/$full/contents/${encPath(p)}", jobj("message" to "Delete $p", "sha" to sha, "branch" to branch))
                                    vm.busyEnd()
                                    if (!r.ok) { vm.fail(r); return@act }
                                    vm.say("File deleted")
                                    vm.replace(Screen.Files(full, branch, path))
                                }
                            }
                        }
                    }
                })
            }
        }
    }
}

@Composable
fun ViewFileScreen(vm: AppVM, s: Screen.ViewFile) {
    var content by remember { mutableStateOf<String?>(null) }
    var sha by remember { mutableStateOf<String?>(null) }
    var size by remember { mutableStateOf(-1L) }
    var message by remember { mutableStateOf<String?>("Loading...") }
    val name = s.path.substringAfterLast("/")
    LaunchedEffect(Unit) {
        val r = vm.api.call("GET", "/repos/${s.full}/contents/${encPath(s.path)}?ref=${urlenc(s.branch)}")
        val o = r.obj
        if (!r.ok || o == null) { message = errText(r); return@LaunchedEffect }
        size = o.optLong("size", -1)
        sha = o.str("sha")
        if (size > 524288) { message = "This file is larger than 512 KB. Use Download below to save it."; return@LaunchedEffect }
        val c = b64dec(o.str("content"))
        if (c == null) { message = "Binary file cannot be displayed as text. Use Download below."; return@LaunchedEffect }
        content = c
        message = null
    }
    AppScreen(vm, "File: $name", footer = {
        BarBtn("Edit", {
            val c = content
            if (c == null) vm.say("File content not loaded for editing") else vm.go(Screen.EditFile(s.full, s.branch, s.path, c, sha))
        }, BtnStyle.Primary, "Edit this file")
        BarBtn("Copy", {
            val c = content
            if (c == null) vm.say("Nothing to copy") else vm.copyText(c, "File content")
        }, desc = "Copy file content")
        BarBtn("Download", {
            val dest = File(vm.downloadDir(), safeName(s.full) + "/" + safeName(name))
            vm.downloadRepoFile(s.full, s.branch, s.path, size, sha, dest, false)
        }, desc = "Download file to phone")
    }) {
        Label("Path: ${s.path}", 13)
        message?.let { Label(it) }
        content?.let { BigText(it) }
    }
}

@Composable
fun EditFileScreen(vm: AppVM, s: Screen.EditFile) {
    var msg by remember { mutableStateOf("Update ${s.path}") }
    var text by remember { mutableStateOf(s.content) }
    AppScreen(vm, "Edit: ${s.path}", footer = {
        BarBtn("Save", {
            val m = msg.trim().ifEmpty { "Update ${s.path}" }
            vm.act {
                vm.busyShow("Saving file")
                val r = vm.putText(s.full, s.path, s.branch, text, m, s.sha)
                vm.busyEnd()
                if (!r.ok) { vm.fail(r); return@act }
                vm.say("File saved")
                vm.popReplace(Screen.ViewFile(s.full, s.branch, s.path))
            }
        }, BtnStyle.Primary, "Save and commit file")
        BarBtn("Paste", {
            val clip = vm.readClipboard()
            if (clip.isEmpty()) { vm.say("Clipboard is empty"); return@BarBtn }
            if (text.isEmpty()) { text = clip; vm.announce("Pasted from clipboard") }
            else vm.chooser("Paste clipboard into editor", listOf("Append to end", "Replace all content")) { i ->
                text = if (i == 1) text + "\n" + clip else clip
                vm.announce("Clipboard pasted")
            }
        }, desc = "Paste from clipboard")
        BarBtn("Copy", { vm.copyText(text, "Editor content") }, desc = "Copy editor text")
    }) {
        Field("Commit message", msg, { msg = it })
        Field("File content", text, { text = it }, FieldKind.Multi)
    }
}

@Composable
fun NewFileScreen(vm: AppVM, s: Screen.NewFile) {
    var name by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("Create file") }
    var text by remember { mutableStateOf("") }
    AppScreen(vm, "New file", footer = {
        BarBtn("Create", {
            val n = name.trim().trim('/')
            if (n.isEmpty()) { vm.say("File name is required"); return@BarBtn }
            val p = (if (s.dir.isNotEmpty()) "${s.dir}/" else "") + n
            val m = msg.trim().ifEmpty { "Create $n" }
            vm.act {
                vm.busyShow("Saving file")
                val r = vm.putText(s.full, p, s.branch, text, m, null)
                vm.busyEnd()
                if (!r.ok) { vm.fail(r); return@act }
                vm.say("File created")
                vm.popReplace(Screen.Files(s.full, s.branch, s.dir))
            }
        }, BtnStyle.Primary, "Create and commit file")
        BarBtn("Paste", {
            val clip = vm.readClipboard()
            if (clip.isEmpty()) vm.say("Clipboard is empty") else { text = clip; vm.announce("Pasted into file content") }
        }, desc = "Paste clipboard into content")
    }) {
        Field("File name (example: notes.txt)", name, { name = it })
        Field("Commit message", msg, { msg = it })
        Field("File content", text, { text = it }, FieldKind.Multi)
    }
}

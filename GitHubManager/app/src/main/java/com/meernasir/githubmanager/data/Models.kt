package com.meernasir.githubmanager.data

import com.meernasir.githubmanager.net.str
import org.json.JSONObject

class Repo(json: JSONObject) {
    val fullName: String = json.str("full_name")
    val name: String = json.str("name")
    val description: String = json.str("description")
    val isPrivate: Boolean = json.optBoolean("private")
    val archived: Boolean = json.optBoolean("archived")
    val defaultBranch: String = json.str("default_branch", "main").ifEmpty { "main" }
    val pushedAt: String = json.str("pushed_at").ifEmpty { json.str("updated_at") }
}

class UploadFile(val abs: String, val rel: String)

/** Remote source of a downloaded APK: a file in the repository ("repo") or a release asset ("release"). */
class ApkOrigin(
    val kind: String,
    val full: String,
    val branch: String = "",
    val path: String = "",
    val assetId: Long = 0,
    val remoteName: String = ""
)

class PickItem(val abs: String, val rel: String)

sealed interface Screen {
    object Login : Screen
    object Home : Screen
    object NewRepo : Screen
    class EditRepo(val repo: Repo) : Screen
    class Files(val full: String, val branch: String, val path: String) : Screen
    class ViewFile(val full: String, val branch: String, val path: String) : Screen
    class EditFile(val full: String, val branch: String, val path: String, val content: String, val sha: String?) : Screen
    class NewFile(val full: String, val branch: String, val dir: String) : Screen
    class Commits(val full: String, val branch: String) : Screen
    class Releases(val full: String, val branch: String) : Screen
    class NewRelease(val full: String, val branch: String) : Screen
    class Branches(val full: String, val current: String) : Screen
    class Collabs(val full: String) : Screen
    class Actions(val full: String, val branch: String) : Screen
    object Apks : Screen
    class Signing(val full: String, val branch: String) : Screen
    object KeyProfile : Screen
    object Settings : Screen
    object ErrorLog : Screen
    object About : Screen
    object TokenInfo : Screen
    object WebLogin : Screen
    class Text(val title: String, val text: String) : Screen

    /** Local storage browser. multi = pick many files/folders (upload); otherwise pick one key file. */
    class Picker(
        val multi: Boolean,
        val root: String,
        val rootTitle: String,
        val onMulti: ((List<PickItem>) -> Unit)? = null,
        val onSingle: ((String, String) -> Unit)? = null
    ) : Screen
}

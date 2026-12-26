package com.meernasir.githubmanager.data

import android.content.Context
import org.json.JSONObject

/** All app settings. Stored in private app storage (backup is disabled in the manifest). */
class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("ghm_settings", Context.MODE_PRIVATE)

    private fun s(k: String) = sp.getString(k, "") ?: ""
    private fun put(k: String, v: String) { sp.edit().putString(k, v).apply() }

    var token: String
        get() = s("token")
        set(v) = put("token", v)
    var user: String
        get() = s("user")
        set(v) = put("user", v)
    var sort: String
        get() = s("sort").ifEmpty { "pushed" }
        set(v) = put("sort", v)
    var keyPath: String
        get() = s("keyPath")
        set(v) = put("keyPath", v)
    var keyAlias: String
        get() = s("keyAlias")
        set(v) = put("keyAlias", v)
    var keyPass: String
        get() = s("keyPass")
        set(v) = put("keyPass", v)
    var keyPass2: String
        get() = s("keyPass2")
        set(v) = put("keyPass2", v)
    var keyVer: String
        get() = s("keyVer")
        set(v) = put("keyVer", v)
    var dark: Boolean
        get() = sp.getBoolean("dark", false)
        set(v) { sp.edit().putBoolean("dark", v).apply() }
    var pins: Set<String>
        get() = HashSet(sp.getStringSet("pins", emptySet()) ?: emptySet())
        set(v) { sp.edit().putStringSet("pins", HashSet(v)).apply() }

    /** repositories (full name) that have Auto Update switched on */
    var autoUpdateRepos: Set<String>
        get() = HashSet(sp.getStringSet("autoUpdateRepos", emptySet()) ?: emptySet())
        set(v) { sp.edit().putStringSet("autoUpdateRepos", HashSet(v)).apply() }

    /** main Lua script chosen for a repository (full name -> path) */
    fun luaMain(full: String): String? = sp.getString("luaMain_" + full, null)
    fun setLuaMain(full: String, path: String) { sp.edit().putString("luaMain_" + full, path).apply() }

    /** Repository (owner/name) whose releases update GitHub Manager itself. */
    var selfUpdateRepo: String
        get() = sp.getString("selfUpdateRepo", "") ?: ""
        set(v) { sp.edit().putString("selfUpdateRepo", v).apply() }

    var selfUpdateLast: Long
        get() = sp.getLong("selfUpdateLast", 0L)
        set(v) { sp.edit().putLong("selfUpdateLast", v).apply() }

    /** Sort order of the phone-storage picker: 0 A-Z, 1 Z-A, 2 newest, 3 oldest, 4 largest, 5 smallest. */
    var pickerSort: Int
        get() = sp.getInt("pickerSort", 0)
        set(v) { sp.edit().putInt("pickerSort", v).apply() }

    /** Folders pinned in the picker (absolute paths): they are shown first. */
    var pinnedFolders: Set<String>
        get() = HashSet(sp.getStringSet("pinnedFolders", emptySet()) ?: emptySet())
        set(v) { sp.edit().putStringSet("pinnedFolders", HashSet(v)).apply() }

    /** The last beta code the developer typed when publishing a beta (to save typing it again). */
    var lastBetaCode: String
        get() = sp.getString("lastBetaCode", "") ?: ""
        set(v) { sp.edit().putString("lastBetaCode", v).apply() }

    /** If the phone's DNS fails, look the address up through secure DNS (DNS over HTTPS) instead. */
    var dnsFallback: Boolean
        get() = sp.getBoolean("dnsFallback", true)
        set(v) { sp.edit().putBoolean("dnsFallback", v).apply() }

    var errorLog: Boolean
        get() = sp.getBoolean("errorLog", false)
        set(v) { sp.edit().putBoolean("errorLog", v).apply() }

    /**
     * Where a downloaded APK came from, so a rename can be mirrored on GitHub.
     * local file name -> JSON {kind: "repo"|"release", full, branch, path, assetId, remoteName}
     */
    fun apkOrigin(localName: String): ApkOrigin? = try {
        val o = JSONObject(s("apkOrigins").ifEmpty { "{}" }).optJSONObject(localName)
        if (o == null) null else ApkOrigin(
            o.optString("kind"), o.optString("full"), o.optString("branch"),
            o.optString("path"), o.optLong("assetId"), o.optString("remoteName")
        )
    } catch (_: Exception) {
        null
    }

    fun setApkOrigin(localName: String, origin: ApkOrigin?) {
        try {
            val all = JSONObject(s("apkOrigins").ifEmpty { "{}" })
            all.remove(localName)
            if (origin != null) {
                all.put(localName, JSONObject()
                    .put("kind", origin.kind).put("full", origin.full).put("branch", origin.branch)
                    .put("path", origin.path).put("assetId", origin.assetId).put("remoteName", origin.remoteName))
            }
            put("apkOrigins", all.toString())
        } catch (_: Exception) {
        }
    }

    /** repo full name -> key version already configured on that repo */
    var synced: Map<String, String>
        get() {
            val out = HashMap<String, String>()
            try {
                val o = JSONObject(s("synced").ifEmpty { "{}" })
                o.keys().forEach { k -> out[k] = o.optString(k) }
            } catch (_: Exception) {
            }
            return out
        }
        set(v) {
            val o = JSONObject()
            v.forEach { (k, x) -> o.put(k, x) }
            put("synced", o.toString())
        }

    fun clearLogin() {
        token = ""
        user = ""
    }
}

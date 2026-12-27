package com.meernasir.githubmanager.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

class SdCard(val path: String, val name: String)

object Storage {

    private fun canWriteHere(dir: File): Boolean = try {
        dir.mkdirs()
        if (!dir.isDirectory) false else {
            val t = File(dir, ".write_test")
            t.writeText("x")
            t.delete()
        }
    } catch (_: Exception) {
        false
    }

    /** Download/GitHubManager when writable, otherwise the app's own external folder. */
    fun downloadDir(ctx: Context): File {
        try {
            val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "GitHubManager")
            if (canWriteHere(pub)) return pub
        } catch (_: Exception) {
        }
        try {
            val ext = ctx.getExternalFilesDir(null)
            if (ext != null) {
                val d = File(ext, "GitHubManager")
                if (canWriteHere(d)) return d
            }
        } catch (_: Exception) {
        }
        val d = File(ctx.filesDir, "GitHubManager")
        d.mkdirs()
        return d
    }

    fun apkDir(ctx: Context): File = File(downloadDir(ctx), "APK").also { it.mkdirs() }
    fun keyDir(ctx: Context): File = File(downloadDir(ctx), "Keystore").also { it.mkdirs() }

    fun hasAllFilesAccess(): Boolean = try {
        if (Build.VERSION.SDK_INT < 30) true else Environment.isExternalStorageManager()
    } catch (_: Exception) {
        true
    }

    fun openAllFilesAccess(ctx: Context) {
        try {
            val i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        } catch (_: Exception) {
            try {
                val i = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
            } catch (_: Exception) {
            }
        }
    }

    fun fileUri(ctx: Context, f: File): Uri =
        FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)

    fun canInstallApks(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 26) ctx.packageManager.canRequestPackageInstalls() else true

    fun openInstallPermissionSettings(ctx: Context) {
        try {
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        } catch (_: Exception) {
        }
    }

    fun listSorted(dir: File): List<File> = try {
        (dir.listFiles() ?: emptyArray()).toList()
    } catch (_: Exception) {
        emptyList()
    }

    /** Removable storage (SD cards). */
    fun sdCards(ctx: Context): List<SdCard> {
        val found = ArrayList<SdCard>()
        val seen = HashSet<String>()
        fun addPath(p: String?, hint: String? = null) {
            if (p.isNullOrEmpty() || seen.contains(p)) return
            if (p.startsWith("/storage/emulated") || p.startsWith("/storage/self") || p.contains("enc_emulated") || p.contains("knox")) return
            val f = File(p)
            if (f.exists() && f.isDirectory) {
                val readable = try { f.listFiles() != null } catch (_: Exception) { false }
                if (readable || !hasAllFilesAccess()) {
                    seen.add(p)
                    found.add(SdCard(p, if (!hint.isNullOrEmpty()) hint else f.name))
                }
            }
        }
        try {
            val dirs = ctx.getExternalFilesDirs(null)
            for (i in 1 until dirs.size) {
                val ap = dirs[i]?.absolutePath ?: continue
                val m = Regex("^(/storage/[^/]+)").find(ap)
                if (m != null) addPath(m.groupValues[1])
            }
        } catch (_: Exception) {
        }
        try {
            val sm = ctx.getSystemService(Context.STORAGE_SERVICE) as android.os.storage.StorageManager
            for (v in sm.storageVolumes) {
                if (v.isRemovable && v.state == Environment.MEDIA_MOUNTED) {
                    val d = if (Build.VERSION.SDK_INT >= 30) v.directory else null
                    if (d != null) addPath(d.absolutePath, v.getDescription(ctx))
                }
            }
        } catch (_: Exception) {
        }
        try {
            for (f in listSorted(File("/storage"))) if (f.isDirectory) addPath(f.absolutePath)
        } catch (_: Exception) {
        }
        return found
    }

    /** Copies a content:// URI chosen with the system picker into [dir] and returns the file and its name. */
    fun copyUri(ctx: Context, uri: Uri, dir: File): Pair<File, String>? = try {
        var name = "file"
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0) ?: "file"
        }
        dir.mkdirs()
        var out = File(dir, name)
        var k = 1
        while (out.exists()) {
            out = File(dir, "${k}_$name"); k++
        }
        ctx.contentResolver.openInputStream(uri)?.use { ins -> out.outputStream().use { ins.copyTo(it) } }
        Pair(out, name)
    } catch (_: Exception) {
        null
    }
}

package com.meernasir.githubmanager.net

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject

/** Streams a file as the request body (binary, no base64), reporting the bytes sent. */
class FileBody(
    private val file: File,
    private val type: MediaType?,
    private val onProgress: (Long, Long) -> Unit
) : RequestBody() {
    override fun contentType(): MediaType? = type
    override fun contentLength(): Long = file.length()
    override fun writeTo(sink: BufferedSink) {
        val total = file.length()
        file.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            var sent = 0L
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                sink.write(buf, 0, n)
                sent += n
                onProgress(sent, total)
            }
        }
    }
}

class LfsResult(val oid: String?, val size: Long, val error: String?)

/**
 * Big files. GitHub's API turns a file into base64 inside one JSON request and refuses request bodies of
 * roughly 100 MB, so repository uploads of about 75 MB and more break half way. These routes send the raw bytes:
 *  - Release assets (up to 2 GB per file),
 *  - Git LFS (the file stays in the repository as a small pointer).
 */
class LargeFiles(private val api: GitHubApi, private val token: () -> String) {
    private fun transient(code: Int) = code == 0 || code == 408 || code == 429 || code in 500..599

    private suspend fun exec(req: Request): Pair<Int, String> = withContext(Dispatchers.IO) {
        try {
            api.heavyClient.newCall(req).await().use { r -> Pair(r.code, r.body?.string() ?: "") }
        } catch (e: IOException) {
            Pair(0, e.javaClass.simpleName + ": " + (e.message ?: e.toString()))
        }
    }

    private fun addHeaders(b: Request.Builder, h: JSONObject?) {
        if (h == null) return
        val keys = h.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            b.header(k, h.getString(k))
        }
    }

    private fun backoff(attempt: Int): Long = minOf(2000L shl (attempt - 1).coerceIn(0, 4), 30_000L)

    // ------------------------------------------------------------------ Release asset
    suspend fun releaseUpload(
        full: String, branch: String, tag: String, file: File, name: String,
        onProgress: (Long, Long) -> Unit, onStatus: (String) -> Unit
    ): String? {
        var rel = api.callRetry("GET", "/repos/$full/releases/tags/${urlenc(tag)}", quiet = true, heavy = false)
        if (rel.code == 404) {
            val body = JSONObject().put("tag_name", tag).put("target_commitish", branch).put("name", "Large files")
                .put("body", "Large files uploaded with GitHub Manager.").put("draft", false).put("prerelease", false)
            rel = api.callRetry("POST", "/repos/$full/releases", body, heavy = false)
        }
        val id = rel.obj?.optLong("id", 0L) ?: 0L
        if (!rel.ok || id == 0L) return errText(rel)

        suspend fun removeSameName() {
            val fresh = api.call("GET", "/repos/$full/releases/$id", quiet = true)
            val assets = fresh.obj?.optJSONArray("assets") ?: return
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name") == name) api.call("DELETE", "/repos/$full/releases/assets/${a.optLong("id")}", quiet = true)
            }
        }
        removeSameName()

        val url = "https://uploads.github.com/repos/$full/releases/$id/assets?name=${urlenc(name)}"
        var last = "Upload failed"
        for (attempt in 1..6) {
            val req = Request.Builder().url(url)
                .header("Accept", "application/vnd.github+json")
                .header("Authorization", "Bearer ${token()}")
                .header("User-Agent", USER_AGENT)
                .post(FileBody(file, "application/octet-stream".toMediaType(), onProgress))
                .build()
            val (code, text) = exec(req)
            if (code in 200..299) return null
            last = if (code == 0) "Network error: $text" else "GitHub error $code: ${text.take(300)}"
            ErrorLog.log(if (code == 0) "NETWORK ERROR" else "GITHUB API ERROR", "POST uploads.github.com releases/$id/assets", code, text.take(1500))
            if (code == 422 && text.contains("already_exists")) {
                removeSameName()
            } else if (!transient(code)) {
                return last
            }
            if (attempt == 6) break
            val wait = backoff(attempt)
            onStatus("Connection problem, starting this file again in ${wait / 1000} s (try ${attempt + 1} of 6)")
            delay(wait)
            api.networkWaiter?.invoke()
        }
        return last
    }

    // ------------------------------------------------------------------ Git LFS
    private suspend fun sha256(file: File): String = withContext(Dispatchers.IO) {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun lfsUpload(full: String, branch: String, file: File, onProgress: (Long, Long) -> Unit, onStatus: (String) -> Unit): LfsResult {
        val size = file.length()
        onStatus("Reading ${file.name} to prepare Git LFS")
        val oid = try {
            sha256(file)
        } catch (e: IOException) {
            return LfsResult(null, size, "Could not read the file: ${e.message}")
        }
        val basic = android.util.Base64.encodeToString("git:${token()}".toByteArray(), android.util.Base64.NO_WRAP)
        val lfsType = "application/vnd.git-lfs+json".toMediaType()
        val batchBody = JSONObject()
            .put("operation", "upload")
            .put("transfers", JSONArray().put("basic"))
            .put("ref", JSONObject().put("name", "refs/heads/$branch"))
            .put("objects", JSONArray().put(JSONObject().put("oid", oid).put("size", size)))
            .toString()

        var batch: JSONObject? = null
        var last = "Git LFS did not answer"
        for (attempt in 1..5) {
            val req = Request.Builder().url("https://github.com/$full.git/info/lfs/objects/batch")
                .header("Accept", "application/vnd.git-lfs+json")
                .header("Authorization", "Basic $basic")
                .header("User-Agent", USER_AGENT)
                .post(batchBody.toRequestBody(lfsType)).build()
            val (code, text) = exec(req)
            if (code in 200..299) {
                batch = try { JSONObject(text) } catch (e: Exception) { null }
                if (batch != null) break
                last = "Git LFS sent an unreadable answer"
            } else {
                last = if (code == 0) "Network error: $text" else "Git LFS error $code: ${text.take(300)}"
                ErrorLog.log("LFS ERROR", "POST lfs batch $full", code, text.take(1500))
                if (!transient(code)) return LfsResult(null, size, last)
            }
            if (attempt < 5) delay(backoff(attempt))
        }
        val obj = batch?.optJSONArray("objects")?.optJSONObject(0) ?: return LfsResult(null, size, last)
        obj.optJSONObject("error")?.let { return LfsResult(null, size, it.optString("message", "Git LFS refused the file")) }
        val actions = obj.optJSONObject("actions") ?: return LfsResult(oid, size, null) // already stored on GitHub
        val upload = actions.optJSONObject("upload") ?: return LfsResult(oid, size, null)
        val href = upload.optString("href")
        val headers = upload.optJSONObject("header")

        var uploaded = false
        for (attempt in 1..6) {
            val rb = Request.Builder().url(href).header("User-Agent", USER_AGENT)
                .put(FileBody(file, "application/octet-stream".toMediaType(), onProgress))
            addHeaders(rb, headers)
            val (code, text) = exec(rb.build())
            if (code in 200..299) { uploaded = true; break }
            last = if (code == 0) "Network error: $text" else "Git LFS upload error $code: ${text.take(300)}"
            ErrorLog.log(if (code == 0) "NETWORK ERROR" else "LFS ERROR", "PUT lfs object $oid", code, text.take(1500))
            if (!transient(code) || attempt == 6) break
            val wait = backoff(attempt)
            onStatus("Connection problem, starting this file again in ${wait / 1000} s (try ${attempt + 1} of 6)")
            delay(wait)
            api.networkWaiter?.invoke()
        }
        if (!uploaded) return LfsResult(null, size, last)

        val verify = actions.optJSONObject("verify")
        if (verify != null) {
            val vb = Request.Builder().url(verify.optString("href"))
                .header("Accept", "application/vnd.git-lfs+json").header("User-Agent", USER_AGENT)
                .post(JSONObject().put("oid", oid).put("size", size).toString().toRequestBody(lfsType))
            addHeaders(vb, verify.optJSONObject("header"))
            val (code, text) = exec(vb.build())
            if (code !in 200..299) {
                ErrorLog.log("LFS ERROR", "POST lfs verify $oid", code, text.take(1500))
                return LfsResult(null, size, "Git LFS could not verify the upload (HTTP $code)")
            }
        }
        return LfsResult(oid, size, null)
    }
}

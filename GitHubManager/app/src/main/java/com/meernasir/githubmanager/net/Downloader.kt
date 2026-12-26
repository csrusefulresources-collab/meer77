package com.meernasir.githubmanager.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * @param expectedSize  exact size in bytes if known (or -1)
 * @param gitSha        git blob SHA-1 (GitHub contents API gives this) used to verify the file
 * @param sha256        optional SHA-256 hex digest (GitHub release assets)
 * @param identity      anything that identifies this exact file version; a leftover partial download of a
 *                      different version is thrown away instead of being resumed
 */
data class DownloadRequest(
    val url: String,
    val dest: File,
    val label: String,
    val accept: String? = null,
    val expectedSize: Long = -1,
    val gitSha: String? = null,
    val sha256: String? = null,
    val identity: String? = null,
    /** Remember where this file came from (used by APK rename sync). */
    val origin: com.meernasir.githubmanager.data.ApkOrigin? = null,
    /** Second route to the same file, tried when the first one keeps breaking without progress. */
    val altUrl: String? = null
)

data class Progress(
    val done: Long,
    val total: Long,
    val speedBps: Long,
    val note: String = ""
)

sealed class DlResult {
    class Ok(val file: File) : DlResult()
    class Fail(val message: String, val code: Int = 0) : DlResult()
}

/**
 * Download with:
 *  - progress callbacks
 *  - partial file (.part) that survives pauses, network drops and app restarts
 *  - automatic resume with HTTP Range
 *  - length check (a stream that ends early is NEVER accepted as complete)
 *  - integrity check (size + git SHA-1 / SHA-256 when available)
 */
class Downloader(private val client: OkHttpClient, private val token: () -> String) {
    /** Waits for the internet to come back (see GitHubApi.networkWaiter). Returns true when it had to wait. */
    var networkWaiter: (suspend () -> Boolean)? = null

    private sealed class Att {
        object Complete : Att()
        class Retry(val msg: String, val delayMs: Long = 1500) : Att()
        class Restart(val msg: String) : Att()
        class Fatal(val msg: String, val code: Int) : Att()
    }

    fun partFile(dest: File) = File(dest.path + ".part")
    private fun metaFile(dest: File) = File(dest.path + ".part.meta")

    fun discardPartial(dest: File) {
        partFile(dest).delete()
        metaFile(dest).delete()
    }

    suspend fun download(req: DownloadRequest, onProgress: (Progress) -> Unit): DlResult =
        withContext(Dispatchers.IO) {
            val dest = req.dest
            dest.parentFile?.mkdirs()
            val part = partFile(dest)
            val meta = metaFile(dest)

            val ident = "id=" + (req.identity ?: "")
            if (part.exists()) {
                val saved = try { meta.readText() } catch (_: Exception) { "" }
                if (saved != ident) part.delete()
            }
            try { meta.writeText(ident) } catch (_: Exception) { }

            val maxAttempts = 15
            var stalls = 0          // tries in a row that brought no new bytes
            var rounds = 0          // hard stop against endless loops
            var verifyFailures = 0
            var lastError = "Download failed"
            val urls = listOfNotNull(req.url, req.altUrl).distinct()
            var urlIndex = 0
            var lastLen = part.length()

            fun switchRoute(why: String) {
                if (urls.size > 1) {
                    urlIndex = (urlIndex + 1) % urls.size
                    stalls = 0
                    onProgress(Progress(part.length(), req.expectedSize, 0, "$why Trying another download route."))
                }
            }

            /** Counts a try as a stall unless the partial file grew; two stalls in a row change the route. */
            fun trackProgress() {
                val len = part.length()
                if (len > lastLen) {
                    lastLen = len
                    stalls = 0
                } else {
                    lastLen = len
                    stalls++
                    if (stalls == 2) switchRoute("No progress.")
                }
            }

            while (stalls < maxAttempts && rounds < 400) {
                currentCoroutineContext().ensureActive()
                rounds++

                var existing = part.length()
                if (req.expectedSize >= 0 && existing > req.expectedSize) {
                    part.delete(); existing = 0
                }
                val alreadyFull = req.expectedSize > 0 && existing == req.expectedSize

                val cur = if (urlIndex == 0) req else req.copy(url = urls[urlIndex])
                val result: Att = if (alreadyFull) Att.Complete else attempt(cur, part, onProgress)

                when (result) {
                    is Att.Complete -> {
                        val problem = verify(req, part)
                        if (problem == null) {
                            finish(part, dest)
                            meta.delete()
                            onProgress(Progress(dest.length(), dest.length(), 0, "Complete and verified"))
                            return@withContext DlResult.Ok(dest)
                        }
                        part.delete()
                        lastLen = 0
                        verifyFailures++
                        lastError = problem
                        if (verifyFailures >= 3) {
                            meta.delete()
                            return@withContext DlResult.Fail("$problem. The file was corrupted several times, nothing was saved.")
                        }
                        // a cached copy on one route can be old: try the other route
                        switchRoute("File check failed.")
                        onProgress(Progress(0, req.expectedSize, 0, "File check failed, downloading again"))
                    }
                    is Att.Retry -> {
                        lastError = result.msg
                        trackProgress()
                        onProgress(Progress(part.length(), req.expectedSize, 0, "${result.msg} Retrying"))
                        delay(minOf(result.delayMs * maxOf(stalls, 1), 10_000L))
                        if (networkWaiter?.invoke() == true) stalls = maxOf(0, stalls - 1)
                    }
                    is Att.Restart -> {
                        lastError = result.msg
                        part.delete()
                        lastLen = 0
                        stalls++
                        if (stalls == 2) switchRoute("Server could not resume.")
                        onProgress(Progress(0, req.expectedSize, 0, result.msg))
                    }
                    is Att.Fatal -> {
                        if (urls.size > 1 && urlIndex < urls.size - 1 && result.code in listOf(401, 403, 404)) {
                            urlIndex++
                            stalls = 0
                            onProgress(Progress(part.length(), req.expectedSize, 0, "Trying another download route."))
                        } else {
                            return@withContext DlResult.Fail(result.msg, result.code)
                        }
                    }
                }
            }
            DlResult.Fail("$lastError (gave up after repeated tries; the partial file is kept, tap download again to continue)")
        }

    private suspend fun attempt(req: DownloadRequest, part: File, onProgress: (Progress) -> Unit): Att {
        val offset = part.length()
        val isApi = req.url.startsWith(API)
        val b = Request.Builder().url(req.url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", if (isApi) (req.accept ?: "application/vnd.github+json") else "*/*")
            .header("Accept-Encoding", "identity") // exact byte counts, no transparent gzip
        if (isApi) b.header("X-GitHub-Api-Version", "2022-11-28")
        val t = token()
        if (t.isNotEmpty() && isApi) b.header("Authorization", "Bearer $t")
        else if (t.isNotEmpty() && req.url.startsWith("https://raw.githubusercontent.com/")) b.header("Authorization", "token $t")
        if (offset > 0) b.header("Range", "bytes=$offset-")
        val call = client.newCall(b.build())

        return coroutineScope {
            val watcher = launch(Dispatchers.Default) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                withContext(Dispatchers.IO) { transfer(call, req, part, offset, onProgress) }
            } finally {
                watcher.cancel()
            }
        }
    }

    private suspend fun transfer(
        call: Call,
        req: DownloadRequest,
        part: File,
        offset0: Long,
        onProgress: (Progress) -> Unit
    ): Att {
        var offset = offset0
        val resp = try {
            call.execute()
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            ErrorLog.logException("DOWNLOAD NETWORK ERROR", req.label, e)
            return Att.Retry("Connection problem: ${e.message ?: "network error"}.")
        }
        resp.use { r ->
            val code = r.code
            if (code == 416 && offset > 0) {
                val total = r.header("Content-Range")?.substringAfter("/")?.trim()?.toLongOrNull()
                return if (total != null && total == offset) Att.Complete else Att.Restart("Server could not resume, starting again.")
            }
            if (code >= 400) {
                val text = try { r.body?.string()?.take(300) ?: "" } catch (_: Exception) { "" }
                val msg = when (code) {
                    401 -> "Token invalid or expired. Log out and login again."
                    404 -> "File not found on GitHub (404)."
                    403 -> if (text.lowercase().contains("rate limit")) "GitHub API rate limit reached. Wait a few minutes and try again." else "Access denied (403)."
                    else -> "GitHub error $code. $text"
                }
                ErrorLog.log("DOWNLOAD HTTP ERROR", req.label, code, text)
                return if (code == 429 || code >= 500 || code == 408) Att.Retry(msg, 3000) else Att.Fatal(msg, code)
            }
            val body = r.body ?: return Att.Retry("Empty response.")

            var append = false
            var total: Long
            if (code == 206) {
                val cr = r.header("Content-Range")
                val start = cr?.substringAfter("bytes ", "")?.substringBefore("-")?.trim()?.toLongOrNull()
                total = cr?.substringAfter("/", "")?.trim()?.toLongOrNull() ?: -1L
                if (start == null || start != offset) return Att.Restart("Server sent the wrong part, starting again.")
                append = true
                if (total < 0 && body.contentLength() >= 0) total = offset + body.contentLength()
            } else {
                // 200: server ignored Range (or this is a fresh download) -> start from zero
                offset = 0
                total = body.contentLength()
            }
            if (total < 0 && req.expectedSize >= 0) total = req.expectedSize

            var done = offset
            var lastBytes = done
            var lastT = System.nanoTime()
            var speed = 0L
            val fos = FileOutputStream(part, append)
            try {
                val ins = body.byteStream()
                val buf = ByteArray(64 * 1024)
                onProgress(Progress(done, total, 0, if (offset > 0) "Resuming" else ""))
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = ins.read(buf)
                    if (n < 0) break
                    fos.write(buf, 0, n)
                    done += n
                    val now = System.nanoTime()
                    if (now - lastT >= 250_000_000L) {
                        speed = (done - lastBytes) * 1_000_000_000L / (now - lastT)
                        lastT = now
                        lastBytes = done
                        onProgress(Progress(done, total, speed, ""))
                    }
                }
                fos.flush()
                try { fos.fd.sync() } catch (_: Exception) { }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                try { fos.flush() } catch (_: Exception) { }
                val pct = if (total > 0) " at ${done * 100 / total}%" else ""
                ErrorLog.logException("DOWNLOAD CONNECTION LOST$pct", req.label, e)
                return Att.Retry("Connection lost$pct.")
            } finally {
                try { fos.close() } catch (_: Exception) { }
            }

            onProgress(Progress(done, total, speed, ""))
            if (total >= 0 && done < total) return Att.Retry("Download ended early ($done of $total bytes).")
            if (total >= 0 && done > total) return Att.Restart("Received more data than expected, starting again.")
            return Att.Complete
        }
    }

    private fun verify(req: DownloadRequest, file: File): String? {
        if (!file.exists()) return "Downloaded file is missing"
        if (req.expectedSize >= 0 && file.length() != req.expectedSize) {
            return "Size mismatch: got ${file.length()} bytes, expected ${req.expectedSize}"
        }
        val git = req.gitSha
        if (!git.isNullOrEmpty()) {
            val md = MessageDigest.getInstance("SHA-1")
            md.update("blob ${file.length()}\u0000".toByteArray(Charsets.UTF_8))
            digestInto(md, file)
            if (!hex(md.digest()).equals(git, ignoreCase = true)) return "Integrity check failed (SHA-1 differs)"
        }
        val s256 = req.sha256
        if (!s256.isNullOrEmpty()) {
            val md = MessageDigest.getInstance("SHA-256")
            digestInto(md, file)
            if (!hex(md.digest()).equals(s256, ignoreCase = true)) return "Integrity check failed (SHA-256 differs)"
        }
        return null
    }

    private fun digestInto(md: MessageDigest, file: File) {
        FileInputStream(file).use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
    }

    private fun hex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) sb.append(String.format("%02x", x))
        return sb.toString()
    }

    private fun finish(part: File, dest: File) {
        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) {
            part.copyTo(dest, overwrite = true)
            part.delete()
        }
    }
}

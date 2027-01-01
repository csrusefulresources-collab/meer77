package com.meernasir.githubmanager.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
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
    private fun segsFile(dest: File) = File(dest.path + ".part.segs")

    fun discardPartial(dest: File) {
        partFile(dest).delete()
        metaFile(dest).delete()
        segsFile(dest).delete()
    }

    // ---------------- parallel download (several connections at once) ----------------
    // One connection often runs fast, then slow, then fast. A big file is split into 3-4 parts that are
    // downloaded at the same time into the same file, so the total speed is much steadier and usually higher.
    // The progress of every part is saved in a .segs file, so pause, network loss and app restarts resume each part.

    private class Seg(val start: Long, val end: Long) {
        @Volatile var done = 0L
    }

    private sealed class SegEnd {
        object Ok : SegEnd()
        class Retry(val msg: String) : SegEnd()
        class Unsupported(val msg: String) : SegEnd()
        class Fatal(val msg: String, val code: Int) : SegEnd()
    }

    private fun readSegs(f: File, total: Long, n: Int): LongArray? = try {
        val parts = f.readText().trim().split("|")
        if (parts.size != 2 || parts[0].toLong() != total) null else {
            val v = parts[1].split(",").map { it.toLong() }
            if (v.size == n) v.toLongArray() else null
        }
    } catch (_: Exception) {
        null
    }

    private fun writeSegs(f: File, total: Long, segs: List<Seg>) {
        try { f.writeText(total.toString() + "|" + segs.joinToString(",") { it.done.toString() }) } catch (_: Exception) { }
    }

    private fun segsDone(f: File): Long = try {
        f.readText().trim().split("|")[1].split(",").sumOf { it.toLong() }
    } catch (_: Exception) {
        0L
    }

    private fun buildRequest(req: DownloadRequest, range: String?): Request {
        val isApi = req.url.startsWith(API)
        val b = Request.Builder().url(req.url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", if (isApi) (req.accept ?: "application/vnd.github+json") else "*/*")
            .header("Accept-Encoding", "identity") // exact byte counts, no transparent gzip
        if (isApi) b.header("X-GitHub-Api-Version", "2022-11-28")
        val t = token()
        if (t.isNotEmpty() && isApi) b.header("Authorization", "Bearer $t")
        else if (t.isNotEmpty() && req.url.startsWith("https://raw.githubusercontent.com/")) b.header("Authorization", "token $t")
        if (range != null) b.header("Range", range)
        return b.build()
    }

    /** Runs one ranged request; the call is cancelled together with the coroutine. */
    private suspend fun <T> withCall(call: Call, block: suspend () -> T): T = coroutineScope {
        val watcher = launch(Dispatchers.Default) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            withContext(Dispatchers.IO) { block() }
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun segmentOnce(req: DownloadRequest, part: File, seg: Seg, total: Long): SegEnd {
        val from = seg.start + seg.done
        val call = client.newCall(buildRequest(req, "bytes=$from-${seg.end}"))
        return withCall(call) {
            val resp: Response = try {
                call.execute()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                return@withCall SegEnd.Retry("Connection problem: ${e.message ?: "network error"}.")
            }
            resp.use { r ->
                val code = r.code
                if (code == 416) return@withCall SegEnd.Retry("Server refused the range, retrying.")
                if (code >= 400) {
                    val text = try { r.body?.string()?.take(200) ?: "" } catch (_: Exception) { "" }
                    ErrorLog.log("DOWNLOAD HTTP ERROR", req.label, code, text)
                    return@withCall if (code == 429 || code >= 500 || code == 408) SegEnd.Retry("GitHub error $code.")
                    else SegEnd.Fatal("Download error $code.", code)
                }
                if (code != 206) return@withCall SegEnd.Unsupported("The server does not support downloading in parts.")
                val cr = r.header("Content-Range")
                val start = cr?.substringAfter("bytes ", "")?.substringBefore("-")?.trim()?.toLongOrNull()
                val tot = cr?.substringAfter("/", "")?.trim()?.toLongOrNull()
                if (start != from || tot != total) return@withCall SegEnd.Unsupported("The server sent a different part than asked.")
                val body = r.body ?: return@withCall SegEnd.Retry("Empty response.")
                val raf = RandomAccessFile(part, "rw")
                try {
                    raf.seek(from)
                    val ins = body.byteStream()
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = ins.read(buf)
                        if (n < 0) break
                        val room = seg.end - (seg.start + seg.done) + 1
                        if (room <= 0) break
                        val take = if (n.toLong() > room) room.toInt() else n
                        raf.write(buf, 0, take)
                        seg.done += take
                    }
                } catch (e: IOException) {
                    currentCoroutineContext().ensureActive()
                    ErrorLog.logException("DOWNLOAD CONNECTION LOST (part)", req.label, e)
                    return@withCall SegEnd.Retry("Connection lost.")
                } finally {
                    try { raf.close() } catch (_: Exception) { }
                }
                if (seg.start + seg.done > seg.end) SegEnd.Ok else SegEnd.Retry("A part ended early.")
            }
        }
    }

    /** One part with its own retries: a part that keeps failing without new bytes gives up after 6 tries. */
    private suspend fun segmentLoop(req: DownloadRequest, part: File, seg: Seg, total: Long): SegEnd {
        var fails = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (seg.start + seg.done > seg.end) return SegEnd.Ok
            val before = seg.done
            val r = segmentOnce(req, part, seg, total)
            if (r is SegEnd.Retry) {
                if (seg.done > before) fails = 0 else fails++
                if (fails >= 6) return r
                delay(minOf(1000L * (fails + 1), 8000L))
                if (networkWaiter?.invoke() == true) fails = maxOf(0, fails - 1)
            } else {
                return r
            }
        }
    }

    /**
     * Downloads [req] in parts. Returns Att.Complete, Att.Retry / Att.Fatal for the main loop, or null when the
     * server cannot do ranged downloads (the caller then downloads the normal way).
     */
    private suspend fun attemptParallel(req: DownloadRequest, part: File, segsFile: File, onProgress: (Progress) -> Unit): Att? {
        val total = req.expectedSize
        val n = if (total >= 48L * 1024 * 1024) 4 else 3
        val size = (total + n - 1) / n
        val segs = (0 until n).map { i -> Seg(i * size, minOf(total - 1, i * size + size - 1)) }.filter { it.start <= it.end }
        val saved = if (segsFile.exists() && part.exists() && part.length() == total) readSegs(segsFile, total, segs.size) else null
        if (saved == null) {
            part.delete()
            segsFile.delete()
            try {
                RandomAccessFile(part, "rw").use { it.setLength(total) }
            } catch (e: IOException) {
                return Att.Fatal("Could not reserve ${total / 1024 / 1024} MB of storage: ${e.message}", 0)
            }
        } else {
            for (i in segs.indices) segs[i].done = minOf(saved[i], segs[i].end - segs[i].start + 1)
        }
        writeSegs(segsFile, total, segs)

        return coroutineScope {
            val workers = segs.map { s -> async { segmentLoop(req, part, s, total) } }
            val reporter = launch(Dispatchers.Default) {
                var lastBytes = segs.sumOf { it.done }
                var lastT = System.nanoTime()
                var lastSaved = lastT
                var smooth = 0.0
                onProgress(Progress(lastBytes, total, 0, "Downloading with ${segs.size} connections"))
                while (true) {
                    delay(500)
                    val done = segs.sumOf { it.done }
                    val now = System.nanoTime()
                    val inst = (done - lastBytes) * 1e9 / (now - lastT)
                    smooth = if (smooth == 0.0) inst else smooth * 0.8 + inst * 0.2 // steady number instead of jumping
                    lastBytes = done
                    lastT = now
                    if (now - lastSaved > 2_000_000_000L) { writeSegs(segsFile, total, segs); lastSaved = now }
                    onProgress(Progress(done, total, smooth.toLong(), ""))
                }
            }
            var keepState = true
            try {
                val ends = workers.awaitAll()
                reporter.cancel()
                val bad = ends.firstOrNull { it !is SegEnd.Ok }
                when (bad) {
                    null -> {
                        keepState = false
                        segsFile.delete()
                        onProgress(Progress(total, total, 0, ""))
                        Att.Complete
                    }
                    is SegEnd.Unsupported -> {
                        keepState = false
                        part.delete()
                        segsFile.delete()
                        null
                    }
                    is SegEnd.Fatal -> {
                        writeSegs(segsFile, total, segs)
                        Att.Fatal(bad.msg, bad.code)
                    }
                    is SegEnd.Retry -> {
                        writeSegs(segsFile, total, segs)
                        Att.Retry(bad.msg)
                    }
                    else -> Att.Retry("Download did not finish.")
                }
            } finally {
                reporter.cancel()
                if (keepState) writeSegs(segsFile, total, segs) // also when paused or cancelled: every part resumes where it stopped
            }
        }
    }

    suspend fun download(req: DownloadRequest, onProgress: (Progress) -> Unit): DlResult =
        withContext(Dispatchers.IO) {
            val dest = req.dest
            dest.parentFile?.mkdirs()
            val part = partFile(dest)
            val meta = metaFile(dest)
            val segs = segsFile(dest)

            val ident = "id=" + (req.identity ?: "")
            if (part.exists()) {
                val saved = try { meta.readText() } catch (_: Exception) { "" }
                if (saved != ident) { part.delete(); segs.delete() }
            }
            try { meta.writeText(ident) } catch (_: Exception) { }

            val maxAttempts = 15
            var stalls = 0          // tries in a row that brought no new bytes
            var rounds = 0          // hard stop against endless loops
            var verifyFailures = 0
            var lastError = "Download failed"
            val urls = listOfNotNull(req.url, req.altUrl).distinct()
            var urlIndex = 0
            var parallelOk = req.expectedSize >= 8L * 1024 * 1024
            /** Bytes really downloaded: a part file that is reserved at full size does not count as progress. */
            fun progressBytes(): Long = if (segs.exists()) segsDone(segs) else part.length()
            fun dropPartial() { part.delete(); segs.delete() }
            var lastLen = progressBytes()

            fun switchRoute(why: String) {
                if (urls.size > 1) {
                    urlIndex = (urlIndex + 1) % urls.size
                    stalls = 0
                    onProgress(Progress(progressBytes(), req.expectedSize, 0, "$why Trying another download route."))
                }
            }

            /** Counts a try as a stall unless the partial file grew; two stalls in a row change the route. */
            fun trackProgress() {
                val len = progressBytes()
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
                    dropPartial(); existing = 0
                }
                val alreadyFull = req.expectedSize > 0 && existing == req.expectedSize && !segs.exists()

                val cur = if (urlIndex == 0) req else req.copy(url = urls[urlIndex])
                val result: Att = if (alreadyFull) {
                    Att.Complete
                } else {
                    // a partial file of the normal kind is finished the normal way; everything else in parts
                    val inParts = parallelOk && (segs.exists() || part.length() == 0L)
                    val par = if (inParts) attemptParallel(cur, part, segs, onProgress) else null
                    if (par == null && inParts) parallelOk = false
                    par ?: attempt(cur, part, onProgress)
                }

                when (result) {
                    is Att.Complete -> {
                        val problem = verify(req, part)
                        if (problem == null) {
                            finish(part, dest)
                            meta.delete()
                            segs.delete()
                            onProgress(Progress(dest.length(), dest.length(), 0, "Complete and verified"))
                            return@withContext DlResult.Ok(dest)
                        }
                        dropPartial()
                        lastLen = 0
                        verifyFailures++
                        lastError = problem
                        if (verifyFailures >= 3) {
                            meta.delete()
                            segs.delete()
                            return@withContext DlResult.Fail("$problem. The file was corrupted several times, nothing was saved.")
                        }
                        // a cached copy on one route can be old: try the other route
                        switchRoute("File check failed.")
                        onProgress(Progress(0, req.expectedSize, 0, "File check failed, downloading again"))
                    }
                    is Att.Retry -> {
                        lastError = result.msg
                        trackProgress()
                        onProgress(Progress(progressBytes(), req.expectedSize, 0, "${result.msg} Retrying"))
                        delay(minOf(result.delayMs * maxOf(stalls, 1), 10_000L))
                        if (networkWaiter?.invoke() == true) stalls = maxOf(0, stalls - 1)
                    }
                    is Att.Restart -> {
                        lastError = result.msg
                        dropPartial()
                        lastLen = 0
                        stalls++
                        if (stalls == 2) switchRoute("Server could not resume.")
                        onProgress(Progress(0, req.expectedSize, 0, result.msg))
                    }
                    is Att.Fatal -> {
                        if (urls.size > 1 && urlIndex < urls.size - 1 && result.code in listOf(401, 403, 404)) {
                            urlIndex++
                            stalls = 0
                            onProgress(Progress(progressBytes(), req.expectedSize, 0, "Trying another download route."))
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
                val buf = ByteArray(256 * 1024)
                onProgress(Progress(done, total, 0, if (offset > 0) "Resuming" else ""))
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = ins.read(buf)
                    if (n < 0) break
                    fos.write(buf, 0, n)
                    done += n
                    val now = System.nanoTime()
                    if (now - lastT >= 500_000_000L) {
                        val inst = (done - lastBytes) * 1_000_000_000L / (now - lastT)
                        speed = if (speed == 0L) inst else (speed * 8 + inst * 2) / 10 // steady number instead of jumping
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

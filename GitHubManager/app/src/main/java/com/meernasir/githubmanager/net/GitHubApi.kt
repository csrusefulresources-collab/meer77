package com.meernasir.githubmanager.net

import android.util.Base64
import android.util.Base64OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val API = "https://api.github.com"
const val USER_AGENT = "GitHubManager-Kotlin"

class ApiResult(
    val code: Int,
    val text: String,
    /** Seconds GitHub asked us to wait (Retry-After header), or -1. */
    val retryAfterSec: Long = -1,
    /** Remaining requests in the rate-limit window, or -1 when unknown. */
    val rateRemaining: Int = -1,
    /** Epoch seconds when the rate-limit window resets, or -1. */
    val rateResetEpoch: Long = -1
) {
    val ok: Boolean get() = code in 200..299
    private val parsed: Any? by lazy { parseJson(text) }
    val obj: JSONObject? get() = parsed as? JSONObject
    val arr: JSONArray? get() = parsed as? JSONArray
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
    cont.invokeOnCancellation {
        try {
            cancel()
        } catch (_: Throwable) {
        }
    }
}


private fun Response.toResult(): ApiResult {
    val txt = body?.string() ?: ""
    return ApiResult(
        code, txt,
        header("Retry-After")?.trim()?.toLongOrNull() ?: -1,
        header("x-ratelimit-remaining")?.trim()?.toIntOrNull() ?: -1,
        header("x-ratelimit-reset")?.trim()?.toLongOrNull() ?: -1
    )
}

/** True for errors that are worth retrying: no connection, timeouts, 5xx, rate limits. */
fun isTransient(r: ApiResult): Boolean {
    if (r.code == 0) return true
    if (r.code == 408 || r.code == 429 || r.code in 500..599) return true
    if (r.code == 403) {
        val t = r.text.lowercase()
        if (t.contains("rate limit") || t.contains("abuse") || t.contains("secondary") || r.retryAfterSec >= 0 || r.rateRemaining == 0) return true
    }
    return false
}

class RetryPolicy(
    val maxAttempts: Int = 5,
    val baseDelayMs: Long = 1500,
    val maxDelayMs: Long = 30_000,
    /** Longest we are willing to wait for a rate-limit reset before giving up. */
    val maxRateWaitMs: Long = 90_000
) {
    fun delayFor(attempt: Int, r: ApiResult): Long {
        val rl = rateWaitMs(r)
        if (rl > 0) return minOf(rl, maxRateWaitMs)
        val exp = baseDelayMs * (1L shl (attempt - 1).coerceIn(0, 10))
        return minOf(exp, maxDelayMs) + (0..500).random()
    }

    /** How long GitHub told us to wait, 0 when it did not say. */
    fun rateWaitMs(r: ApiResult): Long {
        if (r.retryAfterSec >= 0) return r.retryAfterSec * 1000 + 1000
        if (r.rateRemaining == 0 && r.rateResetEpoch > 0) {
            return (r.rateResetEpoch * 1000 - System.currentTimeMillis()).coerceAtLeast(1000) + 1000
        }
        return 0
    }

    fun giveUpOnWait(r: ApiResult): Boolean {
        val w = if (r.retryAfterSec >= 0) r.retryAfterSec * 1000 + 1000
        else if (r.rateRemaining == 0 && r.rateResetEpoch > 0) r.rateResetEpoch * 1000 - System.currentTimeMillis()
        else 0
        return w > maxRateWaitMs
    }
}

val DEFAULT_RETRY = RetryPolicy()

/** A clear explanation of a connection failure, with what to do about it. */
fun networkMessage(raw: String): String {
    val t = raw.lowercase()
    return when {
        t.contains("unknownhost") || t.contains("unable to resolve host") || t.contains("no address associated") ->
            "Cannot reach GitHub: the phone could not look up api.github.com (a DNS problem). The app already retried and tried a backup DNS. " +
                "Check that mobile data or Wi-Fi really has internet. If it keeps happening, switch between Wi-Fi and mobile data, or set Private DNS to Off or Automatic in Android settings. " +
                "This screen reloads by itself when the connection is back."
        t.contains("timeout") || t.contains("timed out") ->
            "GitHub did not answer in time. The connection is slow or unstable. It was tried again; please try once more in a moment."
        t.contains("ssl") || t.contains("certificate") || t.contains("handshake") ->
            "The secure connection to GitHub failed. Check that the phone's date and time are correct and that no VPN or filter is blocking GitHub."
        t.contains("connection reset") || t.contains("connection abort") || t.contains("software caused") ||
            t.contains("broken pipe") || t.contains("unexpected end of stream") || t.contains("stream was reset") ->
            "The connection to GitHub was cut. Please try again."
        t.contains("connectexception") || t.contains("failed to connect") || t.contains("network is unreachable") || t.contains("econnrefused") ->
            "Cannot connect to GitHub. Check the internet connection."
        else -> "Network error: $raw"
    }
}

fun errText(res: ApiResult): String {
    val code = res.code
    if (code == 0) return networkMessage(res.text)
    if (code == 401) return "Token invalid or expired. Log out and login again."
    val o = res.obj
    val m0 = o?.str("message") ?: ""
    if (code == 403 && m0.lowercase().contains("rate limit")) {
        return "GitHub API rate limit reached. Wait a few minutes and try again."
    }
    val m = if (o != null) m0 else res.text.take(200)
    var extra = ""
    val errs = o?.arr("errors")
    if (errs != null && errs.length() > 0) {
        val e = errs.opt(0)
        val t = if (e is JSONObject) e.str("message").ifEmpty { e.str("code") } else e.toString()
        extra = " ($t)"
    }
    return "GitHub error $code: $m$extra"
}

class GitHubApi(private val token: () -> String) {
    /**
     * Set by the app: when a try fails because there is no connection, this waits until the internet is back
     * (up to 30 minutes) and returns true if it had to wait. A wait does not use up one of the retries.
     */
    var networkWaiter: (suspend () -> Boolean)? = null

    /** When the last call failed for lack of a connection (the app reloads the screen when the net comes back). */
    @Volatile var lastNetworkFailureAt: Long = 0L

    /** Normal client: quick calls (listing, reading). */
    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(FallbackDns())
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * Upload / commit client. GitHub can need a long time to answer when a blob has just finished
     * uploading or a commit is being created, so the timeouts are much longer. HTTP/1.1 only: one big
     * streaming POST over a shared HTTP/2 connection is dropped far more easily when the phone switches
     * between Wi-Fi and mobile data or the app goes to the background.
     */
    val heavyClient: OkHttpClient = client.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(300, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)) // never reuse a possibly dead socket
        .build()

    /**
     * Downloads: HTTP/1.1 only, because on many phones and networks GitHub's HTTP/2 downloads are cut with
     * "stream was reset: CANCEL" half way. Plain HTTP/1.1 with resume (Range) finishes reliably.
     */
    val downloadClient: OkHttpClient = client.newBuilder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun builder(url: String, accept: String?): Request.Builder {
        val b = Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", accept ?: "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
        val t = token()
        if (t.isNotEmpty() && url.startsWith(API)) b.header("Authorization", "Bearer $t")
        return b
    }

    private fun record(method: String, url: String, r: ApiResult, quiet: Boolean) {
        if (quiet || r.ok) return
        ErrorLog.log(if (r.code == 0) "NETWORK ERROR" else "GITHUB API ERROR", "$method ${url.removePrefix(API)}", r.code, r.text.take(1500))
    }

    /**
     * @param quiet    do not write a failure to the error log (used for "does it exist?" probes where 404 is normal)
     * @param heavy    use the long-timeout client (commit creation and other final calls)
     */
    suspend fun call(
        method: String,
        pathOrUrl: String,
        body: JSONObject? = null,
        quiet: Boolean = false,
        heavy: Boolean = false,
        autoRetry: Boolean = true
    ): ApiResult =
        withContext(Dispatchers.IO) {
            val url = if (pathOrUrl.startsWith("http")) pathOrUrl else API + pathOrUrl
            val rb: RequestBody? = when {
                method == "POST" || method == "PUT" || method == "PATCH" ->
                    (body?.toString() ?: "{}").toRequestBody(jsonType)
                method == "DELETE" && body != null -> body.toString().toRequestBody(jsonType)
                else -> null
            }
            // reading is safe to repeat: a short DNS or connection hiccup is retried by itself (3 tries)
            val canRetry = autoRetry && (method == "GET" || method == "HEAD")
            var attempt = 1
            var res: ApiResult
            while (true) {
                res = try {
                    val req = builder(url, null).method(method, rb).build()
                    (if (heavy) heavyClient else client).newCall(req).await().use { it.toResult() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    ApiResult(0, (e.javaClass.simpleName + ": " + (e.message ?: e.toString())))
                }
                val temporary = res.code == 0 || res.code == 502 || res.code == 503 || res.code == 504
                if (!canRetry || !temporary || attempt >= 3) break
                ErrorLog.log("RETRY ${attempt + 1}/3", "$method ${url.removePrefix(API)}", res.code, res.text.take(300))
                delay(700L * attempt)
                attempt++
            }
            if (res.code == 0) lastNetworkFailureAt = System.currentTimeMillis()
            record(method, url, res, quiet)
            res
        }

    /**
     * Same as [call] but retries transient failures (no connection, timeout, 5xx, rate limit) with
     * exponential backoff. [onRetry] is told what is happening so the UI can show it.
     */
    suspend fun callRetry(
        method: String,
        pathOrUrl: String,
        body: JSONObject? = null,
        policy: RetryPolicy = DEFAULT_RETRY,
        heavy: Boolean = true,
        quiet: Boolean = false,
        onRetry: (attempt: Int, last: ApiResult, waitMs: Long) -> Unit = { _, _, _ -> }
    ): ApiResult {
        var attempt = 1
        while (true) {
            val r = call(method, pathOrUrl, body, quiet = quiet, heavy = heavy, autoRetry = false)
            if (!isTransient(r) || attempt >= policy.maxAttempts || policy.giveUpOnWait(r)) return r
            val wait = policy.delayFor(attempt, r)
            ErrorLog.log("RETRY ${attempt + 1}/${policy.maxAttempts}", "$method ${pathOrUrl.removePrefix(API)}", r.code, "waiting ${wait} ms before retry")
            onRetry(attempt, r, wait)
            delay(wait)
            if (r.code == 0 && networkWaiter?.invoke() == true) attempt--
            attempt++
        }
    }

    /**
     * Sends a JSON body of the form  prefix + base64(file) + suffix  without loading the file into memory.
     * [onProgress] receives (bytesOfFileSent, fileLength).
     */
    suspend fun uploadBase64(
        method: String,
        pathOrUrl: String,
        file: File,
        prefix: String,
        suffix: String,
        onProgress: (Long, Long) -> Unit
    ): ApiResult = withContext(Dispatchers.IO) {
        val url = if (pathOrUrl.startsWith("http")) pathOrUrl else API + pathOrUrl
        val res = try {
            val body = Base64JsonBody(file, prefix.toByteArray(Charsets.UTF_8), suffix.toByteArray(Charsets.UTF_8), onProgress)
            val req = builder(url, null).method(method, body).build()
            heavyClient.newCall(req).await().use { it.toResult() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            ApiResult(0, (e.javaClass.simpleName + ": " + (e.message ?: e.toString())))
        }
        record(method, url, res, false)
        res
    }

    /** [uploadBase64] with automatic retry + exponential backoff for transient errors. */
    suspend fun uploadBase64Retry(
        method: String,
        pathOrUrl: String,
        file: File,
        prefix: String,
        suffix: String,
        policy: RetryPolicy = DEFAULT_RETRY,
        onRetry: (attempt: Int, last: ApiResult, waitMs: Long) -> Unit = { _, _, _ -> },
        onProgress: (Long, Long) -> Unit
    ): ApiResult {
        var attempt = 1
        while (true) {
            val r = uploadBase64(method, pathOrUrl, file, prefix, suffix, onProgress)
            if (!isTransient(r) || attempt >= policy.maxAttempts || policy.giveUpOnWait(r)) return r
            val wait = policy.delayFor(attempt, r)
            ErrorLog.log("UPLOAD RETRY ${attempt + 1}/${policy.maxAttempts}", file.name, r.code, "waiting ${wait} ms before retry")
            onRetry(attempt, r, wait)
            delay(wait)
            if (r.code == 0 && networkWaiter?.invoke() == true) attempt--
            attempt++
        }
    }

    private class Base64JsonBody(
        val file: File,
        val prefix: ByteArray,
        val suffix: ByteArray,
        val onProgress: (Long, Long) -> Unit
    ) : RequestBody() {
        private val fileLen = file.length()
        private val b64Len = ((fileLen + 2) / 3) * 4

        override fun contentType() = "application/json; charset=utf-8".toMediaType()
        override fun contentLength(): Long = prefix.size + b64Len + suffix.size

        override fun writeTo(sink: BufferedSink) {
            sink.write(prefix)
            val raw = sink.outputStream()
            val nonClosing = object : FilterOutputStream(raw) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    out.write(b, off, len)
                }

                override fun close() {
                    flush()
                }
            }
            val b64: OutputStream = Base64OutputStream(nonClosing, Base64.NO_WRAP)
            FileInputStream(file).use { ins ->
                val buf = ByteArray(64 * 1024)
                var sent = 0L
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    b64.write(buf, 0, n)
                    sent += n
                    onProgress(sent, fileLen)
                }
            }
            b64.close()
            sink.write(suffix)
        }
    }
}

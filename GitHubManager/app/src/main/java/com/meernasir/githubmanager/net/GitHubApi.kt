package com.meernasir.githubmanager.net

import android.util.Base64
import android.util.Base64OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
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

class ApiResult(val code: Int, val text: String) {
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

fun errText(res: ApiResult): String {
    val code = res.code
    if (code == 0) return "Network error: ${res.text}"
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
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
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

    suspend fun call(method: String, pathOrUrl: String, body: JSONObject? = null): ApiResult =
        withContext(Dispatchers.IO) {
            val url = if (pathOrUrl.startsWith("http")) pathOrUrl else API + pathOrUrl
            val rb: RequestBody? = when {
                method == "POST" || method == "PUT" || method == "PATCH" ->
                    (body?.toString() ?: "{}").toRequestBody(jsonType)
                method == "DELETE" && body != null -> body.toString().toRequestBody(jsonType)
                else -> null
            }
            try {
                val req = builder(url, null).method(method, rb).build()
                client.newCall(req).await().use { ApiResult(it.code, it.body?.string() ?: "") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                ApiResult(0, e.message ?: e.toString())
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
        try {
            val body = Base64JsonBody(file, prefix.toByteArray(Charsets.UTF_8), suffix.toByteArray(Charsets.UTF_8), onProgress)
            val req = builder(url, null).method(method, body).build()
            client.newCall(req).await().use { ApiResult(it.code, it.body?.string() ?: "") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            ApiResult(0, e.message ?: e.toString())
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

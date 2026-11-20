package com.banjameri.aankhein

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class Msg(val role: String, val text: String, val imageB64: String? = null)

private suspend fun Call.await(): Response = suspendCancellableCoroutine { c ->
    c.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (c.isActive) c.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) { c.resume(response) }
    })
}

/** OpenRouter, Groq, Gemini, OpenAI and custom endpoints all speak the OpenAI-compatible API. */
object AiClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()
    private val JSON = "application/json".toMediaType()

    fun normalizeUrl(raw: String): String {
        var u = raw.trim().trimEnd('/')
        if (u.isEmpty()) return u
        if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
        for (suffix in listOf("/chat/completions", "/models")) if (u.endsWith(suffix)) u = u.removeSuffix(suffix)
        return u.trimEnd('/')
    }

    private fun cleanKey(k: String) = k.filter { it.code in 33..126 }

    private fun builder(p: Provider, path: String): Request.Builder {
        val base = normalizeUrl(p.baseUrl)
        if (base.toHttpUrlOrNull() == null) throw IOException("The Base URL is not valid: $base")
        val key = cleanKey(p.apiKey)
        if (key.isEmpty()) throw IOException("The API key is empty or has invalid characters.")
        return Request.Builder().url(base + path).header("Authorization", "Bearer $key")
    }

    private suspend fun exec(r: Request): String = withContext(Dispatchers.IO) {
        http.newCall(r).await().use {
            val b = it.body?.string().orEmpty()
            if (!it.isSuccessful) {
                val hint = when (it.code) {
                    401, 403 -> " (the API key was rejected)"
                    404 -> " (check the Base URL or model name)"
                    429 -> " (rate limit or quota reached)"
                    else -> ""
                }
                throw IOException("HTTP ${it.code}$hint: ${b.take(200)}")
            }
            b
        }
    }

    private fun <T> parse(body: String, f: () -> T): T = try { f() } catch (e: JSONException) {
        throw IOException("Unexpected reply from the server. Check the Base URL. It began with: ${body.take(80)}")
    }

    suspend fun listModels(p: Provider): List<String> {
        val body = exec(builder(p, "/models").get().build())
        return parse(body) {
            val a = JSONObject(body).getJSONArray("data")
            (0 until a.length()).map { a.getJSONObject(it).getString("id").removePrefix("models/") }.sorted()
        }
    }

    suspend fun test(p: Provider): String = try {
        "Connection successful. ${listModels(p).size} models available."
    } catch (e: Exception) { "Connection failed: ${e.message ?: e.javaClass.simpleName}" }

    suspend fun chat(p: Provider, model: String, msgs: List<Msg>): String {
        if (model.isBlank()) throw IOException("No model selected for this task. Open Settings, AI providers, Choose models.")
        val arr = JSONArray()
        msgs.forEach { m ->
            val o = JSONObject().put("role", m.role)
            if (m.imageB64 != null) {
                o.put("content", JSONArray()
                    .put(JSONObject().put("type", "text").put("text", m.text))
                    .put(JSONObject().put("type", "image_url").put("image_url",
                        JSONObject().put("url", "data:image/jpeg;base64," + m.imageB64))))
            } else o.put("content", m.text)
            arr.put(o)
        }
        val payload = JSONObject().put("model", model).put("messages", arr).toString()
        val resp = exec(builder(p, "/chat/completions").post(payload.toRequestBody(JSON)).build())
        val content = parse(resp) {
            JSONObject(resp).getJSONArray("choices").getJSONObject(0).getJSONObject("message").opt("content")
        }
        return content?.toString()?.trim().orEmpty().ifBlank { throw IOException("The model returned an empty reply.") }
    }
}

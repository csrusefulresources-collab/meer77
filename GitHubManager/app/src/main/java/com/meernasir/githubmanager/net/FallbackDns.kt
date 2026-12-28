package com.meernasir.githubmanager.net

import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Name lookup that survives a broken phone DNS ("Unable to resolve host api.github.com").
 *  1. the normal system lookup, tried twice (a short DNS hiccup often passes at once),
 *  2. a secure DNS-over-HTTPS lookup (Cloudflare, then Google), reached by IP address so it needs no DNS itself,
 *  3. the address that worked last time (GitHub's addresses rarely change; the secure connection still checks
 *     that the server really is api.github.com).
 */
class FallbackDns : Dns {
    companion object {
        @Volatile var enabled: Boolean = true
    }

    private val lastGood = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()
    private val doh: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    override fun lookup(hostname: String): List<InetAddress> {
        var first: UnknownHostException? = null
        for (attempt in 1..2) {
            try {
                val r = Dns.SYSTEM.lookup(hostname)
                if (r.isNotEmpty()) {
                    lastGood[hostname] = Pair(System.currentTimeMillis(), r)
                    return r
                }
            } catch (e: UnknownHostException) {
                if (first == null) first = e
            }
            if (attempt == 1) {
                try { Thread.sleep(400) } catch (_: InterruptedException) { }
            }
        }
        if (enabled) {
            val secure = dohLookup(hostname)
            if (secure.isNotEmpty()) {
                lastGood[hostname] = Pair(System.currentTimeMillis(), secure)
                ErrorLog.log("DNS FALLBACK", hostname, null, "The phone's DNS failed (${first?.message}); the secure DNS backup found the address.")
                return secure
            }
            val old = lastGood[hostname]
            if (old != null && System.currentTimeMillis() - old.first < 7L * 24 * 3600 * 1000) {
                ErrorLog.log("DNS FALLBACK", hostname, null, "The phone's DNS failed (${first?.message}); using the address that worked before.")
                return old.second
            }
        }
        throw first ?: UnknownHostException("Unable to resolve host \"$hostname\"")
    }

    private fun dohLookup(host: String): List<InetAddress> {
        val urls = listOf(
            "https://1.1.1.1/dns-query?name=$host&type=A",
            "https://8.8.8.8/resolve?name=$host&type=A",
            "https://1.0.0.1/dns-query?name=$host&type=A"
        )
        for (u in urls) {
            try {
                val req = Request.Builder().url(u).header("Accept", "application/dns-json").build()
                doh.newCall(req).execute().use { r ->
                    if (r.isSuccessful) {
                        val answers = JSONObject(r.body?.string() ?: "").optJSONArray("Answer")
                        val out = ArrayList<InetAddress>()
                        if (answers != null) {
                            for (i in 0 until answers.length()) {
                                val a = answers.getJSONObject(i)
                                if (a.optInt("type") == 1) {
                                    try { out.add(InetAddress.getByName(a.optString("data"))) } catch (_: Exception) { }
                                }
                            }
                        }
                        if (out.isNotEmpty()) return out
                    }
                }
            } catch (_: Exception) {
            }
        }
        return emptyList()
    }
}

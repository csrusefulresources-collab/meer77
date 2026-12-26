package com.meernasir.githubmanager.net

import android.util.Base64
import java.net.URLEncoder

fun urlenc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

fun encPath(p: String): String =
    p.split("/").filter { it.isNotEmpty() }.joinToString("/") { urlenc(it) }

fun fmtSize(n: Long): String = when {
    n < 1024 -> "$n bytes"
    n < 1048576 -> String.format("%.1f KB", n / 1024.0)
    else -> String.format("%.1f MB", n / 1048576.0)
}

fun shortDate(d: String?): String = (d ?: "").take(10)

fun safeName(s: String): String = s.replace(Regex("[^A-Za-z0-9._\\-]"), "_")

fun b64enc(text: String): String = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

fun b64dec(b64: String): String? = try {
    String(Base64.decode(b64.replace(Regex("\\s+"), ""), Base64.DEFAULT), Charsets.UTF_8)
} catch (e: Exception) {
    null
}

fun b64encBytes(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

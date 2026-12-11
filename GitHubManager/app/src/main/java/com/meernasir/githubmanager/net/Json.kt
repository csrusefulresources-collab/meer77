package com.meernasir.githubmanager.net

import org.json.JSONArray
import org.json.JSONObject

fun parseJson(text: String): Any? = try {
    val t = text.trim()
    when {
        t.startsWith("{") -> JSONObject(t)
        t.startsWith("[") -> JSONArray(t)
        else -> null
    }
} catch (e: Exception) {
    null
}

fun JSONObject.str(key: String, def: String = ""): String =
    if (isNull(key)) def else optString(key, def)

fun JSONObject.obj(key: String): JSONObject? = optJSONObject(key)
fun JSONObject.arr(key: String): JSONArray? = optJSONArray(key)

fun JSONArray.objects(): List<JSONObject> =
    (0 until length()).mapNotNull { optJSONObject(it) }

fun jobj(vararg p: Pair<String, Any?>): JSONObject {
    val o = JSONObject()
    p.forEach { o.put(it.first, it.second) }
    return o
}

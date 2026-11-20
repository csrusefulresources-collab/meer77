package com.banjameri.aankhein

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.catch
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

val Context.bjmStore by preferencesDataStore("bjm_settings")

class Settings(ctx: Context) {
    private val d = ctx.applicationContext.bjmStore
    private val data = d.data.catch { emit(emptyPreferences()) }
    fun flow(k: String, def: String) = data.map { it[stringPreferencesKey(k)] ?: def }
    suspend fun get(k: String, def: String) = flow(k, def).first()
    suspend fun put(k: String, v: String) { d.edit { it[stringPreferencesKey(k)] = v } }
    fun all() = data.map { p -> p.asMap().mapKeys { it.key.name }.mapValues { it.value.toString() } }
    suspend fun clearAll() { d.edit { it.clear() } }
}

object AppState {
    val last = MutableStateFlow("")
    val status = MutableStateFlow("")
}

enum class GestureAction(val label: String) {
    DESCRIBE_SCREEN("Complete Screen Description"),
    FOCUSED("Focused Item Description"),
    ANALYZE("Detailed Screen Analysis"),
    UNLABELED("Identify Unlabeled Buttons"),
    READ("Read Screen Text"),
    NAVIGATION("Screen Navigation Assistance"),
    OCR("OCR"),
    OPEN_CHAT("Open AI Chat"),
    DESCRIBE_IMAGE("Describe Image"),
    REPEAT_LAST("Repeat Last AI Response"),
    TTS_TOGGLE("Start or Stop Text-to-Speech"),
    NONE("No Action");

    companion object {
        fun from(n: String?, def: GestureAction = NONE) = values().firstOrNull { it.name == n } ?: def
    }
}

object Langs {
    val names = listOf("English", "Urdu", "Roman Urdu", "Hindi", "Arabic", "Spanish", "French")
    fun locale(n: String): Locale = when (n) {
        "Urdu" -> Locale("ur"); "Hindi" -> Locale("hi"); "Arabic" -> Locale("ar")
        "Spanish" -> Locale("es"); "French" -> Locale.FRENCH; else -> Locale.ENGLISH
    }
    fun instruction(n: String) = when (n) {
        "Roman Urdu" -> "Respond in Roman Urdu (Urdu written in Latin letters)."
        else -> "Respond in $n."
    }
}

data class Provider(
    val id: String, val name: String, val baseUrl: String, val apiKey: String,
    val chatModel: String = "", val visionModel: String = ""
)

object SecureStore {
    private const val ALIAS = "banjameri_aes"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        )
        return g.generateKey()
    }
    private fun resetKey() {
        try { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) } catch (t: Throwable) { }
    }
    private fun doEncrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }
    /** Retries once with a fresh key if the stored key is unusable. Throws if secure storage is unavailable. */
    fun encrypt(s: String): String = try { doEncrypt(s) } catch (e: Exception) { resetKey(); doEncrypt(s) }
    fun decrypt(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        return String(c.doFinal(b, 12, b.size - 12))
    }
}

object ProviderRepo {
    suspend fun load(s: Settings): List<Provider> {
        val enc = s.get("providers", "")
        if (enc.isBlank()) return emptyList()
        return try {
            val a = JSONArray(SecureStore.decrypt(enc))
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Provider(o.getString("id"), o.getString("name"), o.getString("baseUrl"), o.getString("apiKey"),
                    o.optString("chatModel"), o.optString("visionModel"))
            }
        } catch (e: Exception) { emptyList() }
    }
    suspend fun save(s: Settings, list: List<Provider>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("baseUrl", it.baseUrl)
                .put("apiKey", it.apiKey).put("chatModel", it.chatModel).put("visionModel", it.visionModel))
        }
        s.put("providers", SecureStore.encrypt(a.toString()))
    }
    suspend fun active(s: Settings): Provider? {
        val l = load(s); val id = s.get("active", "")
        return l.firstOrNull { it.id == id } ?: l.firstOrNull()
    }
}

@Suppress("DEPRECATION")
fun haptic(ctx: Context, ms: Long = 40) {
    val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
    if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)) else v.vibrate(ms)
}

class BJApp : android.app.Application() {
    override fun onCreate() { super.onCreate(); CrashLog.install(this) }
}

/** Saves the last unexpected error to a local file so it can be viewed and shared from Settings. Never contains API keys. */
object CrashLog {
    private fun f(ctx: Context) = java.io.File(ctx.applicationContext.filesDir, "last_error.txt")
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            save(app, e)
            if (prev != null) prev.uncaughtException(t, e)
        }
    }
    fun save(ctx: Context, e: Throwable) {
        try {
            f(ctx).writeText("BanJaMeriAankhein 0.2.0, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                android.util.Log.getStackTraceString(e).take(8000))
        } catch (t: Throwable) { }
    }
    fun read(ctx: Context): String? = try { val x = f(ctx); if (x.exists()) x.readText() else null } catch (t: Throwable) { null }
    fun clear(ctx: Context) { try { f(ctx).delete() } catch (t: Throwable) { } }
}

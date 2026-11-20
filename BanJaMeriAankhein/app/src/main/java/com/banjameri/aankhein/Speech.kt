package com.banjameri.aankhein

import android.content.Context
import android.speech.tts.TextToSpeech

object Speaker {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: (() -> Unit)? = null
    val speaking get() = tts?.isSpeaking == true

    fun init(ctx: Context) {
        if (tts != null) return
        tts = TextToSpeech(ctx.applicationContext) {
            ready = it == TextToSpeech.SUCCESS
            if (ready) { pending?.invoke(); pending = null }
            else AppState.status.value = "Text to speech engine failed to start."
        }
    }
    fun speak(ctx: Context, text: String, rate: Float, pitch: Float, lang: String) {
        init(ctx)
        val t = tts ?: return
        val go = {
            val r = t.setLanguage(Langs.locale(lang))
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED)
                AppState.status.value = "The $lang voice is not installed on this phone. Using the default voice."
            t.setSpeechRate(rate); t.setPitch(pitch)
            t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "bjm")
            Unit
        }
        if (ready) go() else pending = go
    }
    fun stop() { tts?.stop() }
}

suspend fun speakWithSettings(ctx: Context, text: String) {
    val s = Settings(ctx)
    Speaker.speak(ctx, text,
        s.get("tts_rate", "1.0").toFloatOrNull() ?: 1f,
        s.get("tts_pitch", "1.0").toFloatOrNull() ?: 1f,
        s.get("tts_lang", "English"))
}

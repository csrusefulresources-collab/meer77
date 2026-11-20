package com.banjameri.aankhein

import org.junit.Assert.assertEquals
import org.junit.Test

class CoreTest {
    @Test fun gestureFallsBackToNone() { assertEquals(GestureAction.NONE, GestureAction.from("bogus")) }
    @Test fun gestureParses() { assertEquals(GestureAction.READ, GestureAction.from("READ")) }
    @Test fun romanUrduInstruction() { assert(Langs.instruction("Roman Urdu").contains("Latin")) }
    @Test fun everyGestureHasLabel() { GestureAction.values().forEach { assert(it.label.isNotBlank()) } }
}

class UrlTest {
    @org.junit.Test fun addsHttpsAndTrims() {
        assertEquals("https://openrouter.ai/api/v1", AiClient.normalizeUrl(" openrouter.ai/api/v1/ "))
    }
    @org.junit.Test fun stripsPastedEndpoint() {
        assertEquals("https://api.groq.com/openai/v1", AiClient.normalizeUrl("https://api.groq.com/openai/v1/chat/completions"))
    }
}

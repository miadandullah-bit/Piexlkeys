package com.pixelkeys.ime.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Step 7: the Gemini API key must travel in the `x-goog-api-key` header,
 * never in the request URL (where it would leak into logs and proxies),
 * and the refine prompts shared with the on-device path must carry both
 * the instruction and the user's text.
 */
class AiRepositoryGeminiRequestTest {

    @Test
    fun geminiKeyGoesInHeaderNotUrl() {
        val request = AiRepository.buildGeminiRequest(
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            model = "gemini-2.5-flash",
            apiKey = "secret-key-123",
            prompt = "Hello",
            jsonMode = false
        )

        assertEquals("secret-key-123", request.headers["x-goog-api-key"])
        assertFalse("URL must not carry a key query param", request.url.contains("key="))
        assertFalse("URL must not contain the key at all", request.url.contains("secret-key-123"))
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            request.url
        )
        assertTrue(request.bodyJson.contains("Hello"))
    }

    @Test
    fun geminiRequestOmitsHeaderWhenKeyBlank() {
        val request = AiRepository.buildGeminiRequest(
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/",
            model = "",
            apiKey = "  ",
            prompt = "Hi",
            jsonMode = true
        )

        assertNull(request.headers["x-goog-api-key"])
        // Blank model falls back to the provider default; trailing slash trimmed.
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            request.url
        )
        assertTrue(request.bodyJson.contains("application/json"))
    }

    @Test
    fun refinePromptsCarryInstructionAndText() {
        val grammar = AiRepository.buildRefinePrompt(
            "i has a pen",
            AiRepository.ToneMode.FIX_GRAMMAR
        )
        assertTrue(grammar.contains("Fix all grammar"))
        assertTrue(grammar.contains("i has a pen"))

        val cleanBangla = AiRepository.buildRefinePrompt(
            "ami kal jabo",
            AiRepository.ToneMode.CLEAN_BANGLA
        )
        assertTrue(cleanBangla.contains("ami kal jabo"))
        assertTrue(cleanBangla.contains("Unicode Bengali"))
    }

    @Test
    fun translatePromptTargetsRequestedLanguage() {
        val prompt = AiRepository.buildTranslatePrompt("good morning", "Bengali")
        assertTrue(prompt.contains("into Bengali"))
        assertTrue(prompt.contains("good morning"))
    }
}

package com.redline.reprobe8.inference

import com.redline.reprobe8.llm.GEMINI_NANO_MODEL_ID
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.LOCAL_LLM_PROVIDER_INFO
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.llm.isGeminiNano
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceReadinessTest {

    private fun nano(availability: LlmProviderAvailability) = LlmProviderInfo(
        id = "gemini-nano",
        label = "Gemini Nano (AICore)",
        activeModelId = GEMINI_NANO_MODEL_ID,
        contextLimitTokens = 4096,
        toolCallingSupported = true,
        availability = availability,
    )

    @Test
    fun `local server readiness follows health and does not claim prompts stay off device`() {
        val online = inferenceReadiness(LOCAL_LLM_PROVIDER_INFO, ServerStatus.ONLINE)
        assertTrue(online.ready)
        assertTrue(online.title.contains("READY"))
        assertFalse(online.detail.contains("never sends prompts", ignoreCase = true))

        val offline = inferenceReadiness(LOCAL_LLM_PROVIDER_INFO, ServerStatus.OFFLINE)
        assertFalse(offline.ready)
        assertTrue(offline.detail.contains("Unable to reach inference server."))
    }

    @Test
    fun `nano readiness reflects availability states`() {
        val available = inferenceReadiness(nano(LlmProviderAvailability.AVAILABLE), ServerStatus.ONLINE)
        assertTrue(available.ready)
        assertTrue(available.title.contains("GEMINI NANO READY"))

        val downloadable = inferenceReadiness(nano(LlmProviderAvailability.DOWNLOADABLE), ServerStatus.OFFLINE)
        assertFalse(downloadable.ready)
        assertTrue(downloadable.detail.contains("Settings"))

        val downloading = inferenceReadiness(nano(LlmProviderAvailability.DOWNLOADING), ServerStatus.OFFLINE)
        assertFalse(downloading.ready)
        assertTrue(downloading.title.contains("DOWNLOADING"))

        val unavailable = inferenceReadiness(nano(LlmProviderAvailability.UNAVAILABLE), ServerStatus.OFFLINE)
        assertFalse(unavailable.ready)
        assertTrue(unavailable.title.contains("UNAVAILABLE"))
    }
}

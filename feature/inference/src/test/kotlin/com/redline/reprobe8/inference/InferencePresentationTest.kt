package com.redline.reprobe8.inference

import com.redline.reprobe8.llm.GEMINI_NANO_MODEL_ID
import com.redline.reprobe8.llm.LOCAL_LLM_PROVIDER_INFO
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LlmProviderInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InferencePresentationTest {

    @Test
    fun `quick prompt templates expose the five required actions with editable bodies`() {
        assertEquals(
            listOf(
                "Summarize Self-Diagnosis snapshot",
                "Analyze probe results",
                "Explain an error and suggest next checks",
                "Write an engagement report",
                "Review a finding for false positives",
            ),
            QUICK_PROMPT_TEMPLATES.map { it.title },
        )
        assertTrue(QUICK_PROMPT_TEMPLATES.map { it.id }.toSet().size == QUICK_PROMPT_TEMPLATES.size)
        assertTrue(QUICK_PROMPT_TEMPLATES.all { it.body.isNotBlank() })
    }

    @Test
    fun `context budget status warns when input plus output exceeds model context`() {
        val model = LlmModel(id = "test", contextLimit = 4096)

        val ok = contextBudgetStatus(model, estimatedInputTokens = 1000, maxTokens = 1024)
        assertEquals(ContextBudgetSeverity.OK, ok.severity)
        assertNull(ok.message)
        assertEquals(2024, ok.totalTokens)
        assertEquals(4096, ok.contextLimit)

        val exceeded = contextBudgetStatus(model, estimatedInputTokens = 3600, maxTokens = 1024)
        assertEquals(ContextBudgetSeverity.EXCEEDED, exceeded.severity)
        assertEquals(4624, exceeded.totalTokens)
        val message = exceeded.message
        assertNotNull(message)
        assertTrue(message.orEmpty().contains("exceeds"))
        assertTrue(message.orEmpty().contains("MAX_TOKENS"))
        assertTrue(message.orEmpty().contains("shorten", ignoreCase = true))
    }

    @Test
    fun `generation stats compute elapsed time and approximate tokens per second`() {
        val content = "a".repeat(800)
        val stats = buildGenerationStats(startedAtMs = 1_000, finishedAtMs = 3_000, content = content)

        assertEquals(2_000L, stats.elapsedMs)
        assertEquals(200, stats.outputTokens)
        assertEquals(100.0, stats.tokensPerSecond, 0.001)
        assertEquals("2.0s · 200 tok · 100.0 tok/s", formatGenerationStats(stats))
    }

    @Test
    fun `generation stats include reasoning tokens and handle zero duration`() {
        val stats = buildGenerationStats(
            startedAtMs = 5_000,
            finishedAtMs = 5_000,
            content = "x".repeat(40),
            reasoning = "y".repeat(40),
        )

        assertEquals(0L, stats.elapsedMs)
        assertEquals(20, stats.outputTokens)
        assertTrue(stats.tokensPerSecond.isFinite())
        assertTrue(formatGenerationStats(stats).startsWith("0.0s · 20 tok"))
    }

    @Test
    fun `system prompt presets cover required roles and default matches diagnostic prompt`() {
        assertEquals(
            listOf("diagnostic", "report", "re_analyst", "field_operator"),
            SYSTEM_PROMPT_PRESETS.map { it.id },
        )
        assertEquals(
            listOf(
                "Diagnostic assistant",
                "Report writer",
                "Reverse-engineering analyst",
                "Concise field operator",
            ),
            SYSTEM_PROMPT_PRESETS.map { it.label },
        )
        assertEquals(DEFAULT_SYSTEM_PROMPT_PRESET_ID, "diagnostic")
        assertEquals(INFERENCE_SYSTEM_PROMPT, resolveSystemPrompt(DEFAULT_SYSTEM_PROMPT_PRESET_ID, ""))
        assertEquals(SYSTEM_PROMPT_PRESETS[1].instruction, resolveSystemPrompt("report", "   "))
        assertEquals("Use my custom prompt", resolveSystemPrompt("report", "  Use my custom prompt  "))
        assertEquals(INFERENCE_SYSTEM_PROMPT, resolveSystemPrompt("missing", ""))
    }

    @Test
    fun `source follow-up suggestions appear only with a source handoff`() {
        assertTrue(sourceFollowUpSuggestions(null).isEmpty())
        assertTrue(sourceFollowUpSuggestions("   ").isEmpty())

        val suggestions = sourceFollowUpSuggestions("Network probe")
        assertEquals(
            listOf("Prioritize findings", "Draft next test", "Summarize for report"),
            suggestions.map { it.title },
        )
        assertTrue(suggestions.all { it.body.isNotBlank() })
        assertEquals("From: Network probe", inferenceSourceChip("Network probe"))
    }

    @Test
    fun `conversation markdown export includes roles content and reasoning`() {
        val markdown = conversationToMarkdown(
            listOf(
                ChatUiMessage(id = 1, role = ChatRole.USER, content = "Check DNS", sourceLabel = "Network probe"),
                ChatUiMessage(id = 2, role = ChatRole.ASSISTANT, content = "Looks good.", reasoning = "Parsed results"),
            ),
        )

        assertTrue(markdown.contains("## USER"))
        assertTrue(markdown.contains("Check DNS"))
        assertTrue(markdown.contains("## ASSISTANT"))
        assertTrue(markdown.contains("Looks good."))
        assertTrue(markdown.contains("Parsed results"))
        assertTrue(markdown.contains("From: Network probe"))
    }

    @Test
    fun `assistant provider metadata labels fallback and primary providers`() {
        assertEquals(
            "Fallback: Local server (llama.cpp)",
            assistantProviderMetadata(
                ChatUiMessage(
                    id = 1,
                    role = ChatRole.ASSISTANT,
                    content = "answer",
                    providerLabel = "Local server (llama.cpp)",
                    actualModelId = "Qwen3.5-4B-IQ4_NL",
                    fallbackUsed = true,
                ),
            ),
        )
        assertEquals(
            "Gemini Nano (AICore) · gemini-nano",
            assistantProviderMetadata(
                ChatUiMessage(
                    id = 2,
                    role = ChatRole.ASSISTANT,
                    content = "answer",
                    providerLabel = "Gemini Nano (AICore)",
                    actualModelId = "gemini-nano",
                ),
            ),
        )
        assertNull(assistantProviderMetadata(ChatUiMessage(id = 3, role = ChatRole.ASSISTANT, content = "answer")))
        assertNull(
            assistantProviderMetadata(
                ChatUiMessage(
                    id = 4,
                    role = ChatRole.USER,
                    content = "question",
                    providerLabel = "Provider",
                    actualModelId = "model",
                ),
            ),
        )
    }

    @Test
    fun `prompt relay stores prompt and source label atomically and consumes once`() {
        try {
            InferencePromptRelay.consume()
            InferencePromptRelay.submit("PROBE REPORT", "Network probe")
            assertEquals(
                PendingInferencePrompt(prompt = "PROBE REPORT", sourceLabel = "Network probe"),
                InferencePromptRelay.pendingPrompt.value,
            )

            InferencePromptRelay.submit("PLAIN PROMPT")
            assertEquals(
                PendingInferencePrompt(prompt = "PLAIN PROMPT", sourceLabel = null),
                InferencePromptRelay.pendingPrompt.value,
            )

            InferencePromptRelay.consume()
            assertNull(InferencePromptRelay.pendingPrompt.value)
        } finally {
            InferencePromptRelay.consume()
        }
    }

    @Test
    fun `offline endpoint text shows configured base url for local server only`() {
        assertEquals(
            "Endpoint: http://127.0.0.1:8080/v1",
            offlineEndpointText(LOCAL_LLM_PROVIDER_INFO, "http://127.0.0.1:8080/v1"),
        )
        val nano = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 4096,
            toolCallingSupported = true,
            availability = LlmProviderAvailability.AVAILABLE,
        )
        assertNull(offlineEndpointText(nano, "http://127.0.0.1:8080/v1"))
        assertFalse(offlineEndpointText(LOCAL_LLM_PROVIDER_INFO, "  ") != null)
    }
}

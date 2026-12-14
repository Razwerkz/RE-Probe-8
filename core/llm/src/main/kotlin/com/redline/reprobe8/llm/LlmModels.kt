package com.redline.reprobe8.llm

import kotlinx.serialization.Serializable

/** Default on-device llama.cpp server base URL (configurable in Settings). */
const val DEFAULT_LLM_BASE_URL = "http://127.0.0.1:8080/v1"

/** Default completion budget. The token floor warns below [MIN_RECOMMENDED_MAX_TOKENS]. */
const val DEFAULT_MAX_TOKENS = 1024
const val MIN_RECOMMENDED_MAX_TOKENS = 512

/** Health poll cadence while the app is foregrounded. */
const val HEALTH_POLL_INTERVAL_MS = 5_000L

fun isBelowRecommendedTokenFloor(maxTokens: Int): Boolean =
    maxTokens < MIN_RECOMMENDED_MAX_TOKENS

enum class ServerStatus {
    ONLINE,
    OFFLINE,
    ;

    val isOnline: Boolean get() = this == ONLINE
}

enum class ModelLoadStatus { LOADED, SLEEPING, UNLOADED, UNKNOWN }

data class LlmModel(
    val id: String,
    val contextLimit: Int = ContextTrimmer.contextLimitFor(id),
    val status: ModelLoadStatus = ModelLoadStatus.UNKNOWN,
) {
    val contextLabel: String get() = if (contextLimit <= ContextTrimmer.CONTEXT_8K) "8k" else "16k"
}

/** Exact fallback model IDs used when `GET /v1/models` is unreachable. */
val FALLBACK_MODELS: List<LlmModel> = listOf(
    LlmModel(id = "Qwen3.5-2B-IQ4_NL"),
    LlmModel(id = "Qwen3.5-4B-IQ4_NL"),
    LlmModel(id = "gemma-4-E2B-it-Q4_K_M"),
    LlmModel(id = "gemma-4-E4B-it-Q4_0"),
)

@Serializable
data class ChatMessage(
    val role: String,
    val content: String,
) {
    companion object {
        const val ROLE_SYSTEM = "system"
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"

        fun system(content: String): ChatMessage = ChatMessage(ROLE_SYSTEM, content)
        fun user(content: String): ChatMessage = ChatMessage(ROLE_USER, content)
        fun assistant(content: String): ChatMessage = ChatMessage(ROLE_ASSISTANT, content)
    }
}

data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    val temperature: Double? = null,
)

sealed interface ChatStreamEvent {
    data class ReasoningDelta(val text: String) : ChatStreamEvent
    data class ContentDelta(val text: String) : ChatStreamEvent

    data class Completed(
        val finishReason: String?,
        val contentChars: Int,
        val reasoningChars: Int,
        val truncated: Boolean,
        val suggestedMaxTokens: Int? = null,
    ) : ChatStreamEvent
}

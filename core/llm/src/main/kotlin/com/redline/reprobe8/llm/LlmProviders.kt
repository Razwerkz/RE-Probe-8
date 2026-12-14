package com.redline.reprobe8.llm

const val GEMINI_NANO_MODEL_ID = "gemini-nano"
const val LOCAL_TOOL_MODEL_ID = "Qwen3.5-4B-IQ4_NL"

enum class LlmProviderMode {
    AUTO,
    GEMINI_NANO,
    LOCAL_SERVER,
    ;

    companion object {
        fun parseStored(raw: String?): LlmProviderMode =
            entries.firstOrNull { it.name == raw } ?: AUTO
    }
}

enum class LlmProviderKind {
    GEMINI_NANO,
    LOCAL_SERVER,
}

enum class LlmProviderAvailability {
    AVAILABLE,
    DOWNLOADABLE,
    DOWNLOADING,
    UNAVAILABLE,
}

data class LlmProviderInfo(
    val id: String,
    val label: String,
    val activeModelId: String,
    val contextLimitTokens: Int,
    val toolCallingSupported: Boolean,
    val availability: LlmProviderAvailability = LlmProviderAvailability.AVAILABLE,
)

val LlmProviderInfo.isGeminiNano: Boolean
    get() = id == "gemini-nano" || activeModelId == GEMINI_NANO_MODEL_ID

val LlmProviderInfo.toolRunBlockedReason: String?
    get() = when (availability) {
        LlmProviderAvailability.DOWNLOADABLE ->
            "$label is downloadable; open Settings → Gemini Nano (AICore) to download it."

        LlmProviderAvailability.DOWNLOADING ->
            "$label is still downloading; wait for the download in Settings → Gemini Nano (AICore) to finish."

        LlmProviderAvailability.UNAVAILABLE ->
            "$label is unavailable; open Settings → Gemini Nano (AICore) to download or update it."

        LlmProviderAvailability.AVAILABLE -> if (!toolCallingSupported) {
            "$label does not support tool calling on this device; switch provider to Auto or Local server in Settings."
        } else {
            null
        }
    }

val LOCAL_LLM_PROVIDER_INFO = LlmProviderInfo(
    id = "local-server",
    label = "Local server (llama.cpp)",
    activeModelId = LOCAL_TOOL_MODEL_ID,
    contextLimitTokens = ContextTrimmer.CONTEXT_16K,
    toolCallingSupported = true,
)

data class ProviderSelection(
    val inference: LlmProviderKind,
    val hacking: LlmProviderKind,
)

fun selectProviders(
    mode: LlmProviderMode,
    nanoAvailable: Boolean,
    nanoToolCallingSupported: Boolean,
): ProviderSelection = when (mode) {
    LlmProviderMode.LOCAL_SERVER -> ProviderSelection(
        inference = LlmProviderKind.LOCAL_SERVER,
        hacking = LlmProviderKind.LOCAL_SERVER,
    )

    LlmProviderMode.GEMINI_NANO -> ProviderSelection(
        inference = LlmProviderKind.GEMINI_NANO,
        hacking = LlmProviderKind.GEMINI_NANO,
    )

    LlmProviderMode.AUTO -> ProviderSelection(
        inference = if (nanoAvailable) LlmProviderKind.GEMINI_NANO else LlmProviderKind.LOCAL_SERVER,
        hacking = if (nanoAvailable && nanoToolCallingSupported) {
            LlmProviderKind.GEMINI_NANO
        } else {
            LlmProviderKind.LOCAL_SERVER
        },
    )
}

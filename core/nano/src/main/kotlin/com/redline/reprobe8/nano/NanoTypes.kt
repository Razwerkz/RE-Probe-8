package com.redline.reprobe8.nano

import kotlinx.serialization.json.JsonObject

enum class NanoFeatureStatus {
    UNAVAILABLE,
    DOWNLOADABLE,
    DOWNLOADING,
    AVAILABLE,
}

enum class NanoReleaseStage {
    STABLE,
    PREVIEW,
}

enum class NanoPreference {
    FULL,
    FAST,
}

data class NanoModelConfig(
    val releaseStage: NanoReleaseStage = NanoReleaseStage.STABLE,
    val preference: NanoPreference = NanoPreference.FULL,
) {
    companion object {
        val STABLE_DEFAULT = NanoModelConfig(NanoReleaseStage.STABLE, NanoPreference.FULL)
        val PREVIEW_FAST = NanoModelConfig(NanoReleaseStage.PREVIEW, NanoPreference.FAST)
    }
}

data class NanoCapabilities(
    val status: NanoFeatureStatus,
    val config: NanoModelConfig,
    val baseModelName: String? = null,
    val tokenLimit: Int = 4096,
    val functionCalling: Boolean = false,
    val thinking: Boolean = false,
    val error: String? = null,
)

sealed interface NanoDownloadEvent {
    data class Started(val totalBytes: Long) : NanoDownloadEvent
    data class Progress(val downloadedBytes: Long, val totalBytes: Long) : NanoDownloadEvent
    data object Completed : NanoDownloadEvent
    data class Failed(val message: String) : NanoDownloadEvent
}

enum class NanoRole {
    USER,
    MODEL,
}

sealed interface NanoPart {
    data class Text(val text: String) : NanoPart
    data class FunctionCall(val id: String?, val name: String, val argumentsJson: String) : NanoPart
    data class FunctionResponse(val id: String?, val name: String, val responseText: String) : NanoPart
}

data class NanoContent(
    val role: NanoRole,
    val parts: List<NanoPart>,
)

data class NanoToolDeclaration(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject,
)

data class NanoGenerateRequest(
    val systemInstruction: String? = null,
    val contents: List<NanoContent>,
    val tools: List<NanoToolDeclaration> = emptyList(),
    val maxOutputTokens: Int,
    val enableThinking: Boolean = false,
)

data class NanoFunctionCall(
    val id: String?,
    val name: String,
    val argumentsJson: String,
)

sealed interface NanoStreamEvent {
    data class ThoughtDelta(val text: String) : NanoStreamEvent
    data class TextDelta(val text: String) : NanoStreamEvent
    data class ToolCalls(val calls: List<NanoFunctionCall>) : NanoStreamEvent
}

class NanoException(
    val code: String? = null,
    val retryDelayMs: Long? = null,
    message: String,
) : Exception(message)

object NanoErrorCodes {
    const val BUSY = "BUSY"
    const val BATTERY_QUOTA = "PER_APP_BATTERY_USE_QUOTA_EXCEEDED"
    const val BACKGROUND_BLOCKED = "BACKGROUND_USE_BLOCKED"
    const val NOT_AVAILABLE = "NOT_AVAILABLE"
    const val NEEDS_SYSTEM_UPDATE = "NEEDS_SYSTEM_UPDATE"
    const val FEATURE_NOT_FOUND = "FEATURE_NOT_FOUND"
    const val AICORE_INCOMPATIBLE = "AICORE_INCOMPATIBLE"
    const val NOT_ENOUGH_DISK_SPACE = "NOT_ENOUGH_DISK_SPACE"
    const val REQUEST_TOO_LARGE = "REQUEST_TOO_LARGE"
    const val REQUEST_TOO_SMALL = "REQUEST_TOO_SMALL"
}

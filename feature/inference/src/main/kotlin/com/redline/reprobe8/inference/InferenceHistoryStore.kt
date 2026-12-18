package com.redline.reprobe8.inference

import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

const val HISTORY_FORMAT_VERSION = 1
const val MAX_HISTORY_FILE_BYTES = 512 * 1024
const val MAX_STORED_SESSIONS = 30

internal fun truncatePreservingSurrogates(content: String, maxChars: Int): String {
    if (content.length <= maxChars) return content
    if (maxChars <= 0) return ""
    val end = if (Character.isHighSurrogate(content[maxChars - 1])) maxChars - 1 else maxChars
    return content.substring(0, end.coerceAtLeast(0))
}

@Serializable
data class StoredChatMessage(
    val id: Long,
    val role: String,
    val content: String = "",
    val reasoning: String = "",
    val truncated: Boolean = false,
    val suggestedMaxTokens: Int? = null,
    val stopped: Boolean = false,
    val error: String? = null,
    val providerLabel: String? = null,
    val actualModelId: String? = null,
    val fallbackUsed: Boolean = false,
    val sourceLabel: String? = null,
    val attachmentName: String? = null,
    val statsElapsedMs: Long? = null,
    val statsOutputTokens: Int? = null,
    val statsTokensPerSecond: Double? = null,
)

@Serializable
data class StoredInferenceSession(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val selectedModelId: String? = null,
    val providerId: String? = null,
    val providerLabel: String? = null,
    val systemPromptPresetId: String = DEFAULT_SYSTEM_PROMPT_PRESET_ID,
    val customSystemPrompt: String = "",
    val showReasoningByDefault: Boolean = true,
    val pinnedMessageIds: List<Long> = emptyList(),
    val excludedMessageIds: List<Long> = emptyList(),
    val reasoningExpandedById: Map<String, Boolean> = emptyMap(),
    val sourceLabel: String? = null,
    val messages: List<StoredChatMessage> = emptyList(),
)

@Serializable
private data class InferenceHistoryFile(
    val version: Int = HISTORY_FORMAT_VERSION,
    val sessions: List<StoredInferenceSession> = emptyList(),
)

enum class HistoryLoadIssue { CORRUPTED, VERSION_MISMATCH }

data class HistoryLoadResult(
    val sessions: List<StoredInferenceSession>,
    val issue: HistoryLoadIssue? = null,
)

data class InferenceSessionSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val messageCount: Int,
    val preview: String,
    val providerLabel: String? = null,
    val selectedModelId: String? = null,
)

class InferenceHistoryStore(
    private val file: File,
    private val maxBytes: Int = MAX_HISTORY_FILE_BYTES,
    private val maxSessions: Int = MAX_STORED_SESSIONS,
) {
    fun load(): HistoryLoadResult {
        if (!file.exists()) return HistoryLoadResult(emptyList())
        val text = runCatching { file.readText() }.getOrNull()
            ?: return HistoryLoadResult(emptyList(), HistoryLoadIssue.CORRUPTED)
        if (text.isBlank()) return HistoryLoadResult(emptyList())
        val parsed = runCatching { json.decodeFromString<InferenceHistoryFile>(text) }.getOrNull()
            ?: return HistoryLoadResult(emptyList(), HistoryLoadIssue.CORRUPTED)
        if (parsed.version != HISTORY_FORMAT_VERSION) {
            quarantineUnsupportedFile()
            return HistoryLoadResult(emptyList(), HistoryLoadIssue.VERSION_MISMATCH)
        }
        return HistoryLoadResult(parsed.sessions)
    }

    private fun quarantineUnsupportedFile() {
        val parent = file.parentFile
        val backup = if (parent != null) {
            File(parent, file.name + ".bak")
        } else {
            File(file.absolutePath + ".bak")
        }
        try {
            if (backup.exists()) backup.delete()
            if (!file.renameTo(backup)) {
                file.copyTo(backup, overwrite = true)
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * Writes sessions newest-first while enforcing the session-count and
     * byte-size caps. Returns the sessions actually persisted so callers can
     * mirror any trimming in memory.
     */
    fun save(sessions: List<StoredInferenceSession>): List<StoredInferenceSession> {
        val maxCount = maxSessions.coerceAtLeast(0)
        var candidates = sessions
            .sortedByDescending { it.updatedAt }
            .distinctBy { it.id }
            .take(maxCount)
            .toMutableList()
        var payload = serialize(candidates)

        while (candidates.size > 1 && payload.toByteArray(Charsets.UTF_8).size > maxBytes) {
            candidates.removeAt(candidates.lastIndex)
            payload = serialize(candidates)
        }

        while (candidates.size == 1 && payload.toByteArray(Charsets.UTF_8).size > maxBytes) {
            val single = candidates.single()
            val next = when {
                single.messages.size > 1 -> single.copy(messages = single.messages.drop(1))
                single.messages.size == 1 -> {
                    val message = single.messages.single()
                    val excessBytes = payload.toByteArray(Charsets.UTF_8).size - maxBytes
                    when {
                        message.reasoning.isNotEmpty() -> {
                            val keep = (message.reasoning.length - excessBytes - 32).coerceAtLeast(0)
                            val newReasoning = truncatePreservingSurrogates(message.reasoning, keep)
                            if (newReasoning == message.reasoning) {
                                null
                            } else {
                                single.copy(messages = listOf(message.copy(reasoning = newReasoning)))
                            }
                        }

                        message.content.isEmpty() -> null

                        else -> {
                            val keep = (message.content.length - excessBytes - 32).coerceAtLeast(0)
                            val newContent = truncatePreservingSurrogates(message.content, keep)
                            if (newContent == message.content) {
                                null
                            } else {
                                single.copy(messages = listOf(message.copy(content = newContent)))
                            }
                        }
                    }
                }

                else -> null
            }
            if (next == null) {
                candidates = mutableListOf()
                payload = serialize(candidates)
                break
            }
            candidates = mutableListOf(next)
            payload = serialize(candidates)
        }

        writePayload(payload)
        return candidates.toList()
    }

    private fun serialize(sessions: List<StoredInferenceSession>): String =
        json.encodeToString(InferenceHistoryFile(version = HISTORY_FORMAT_VERSION, sessions = sessions))

    private fun writePayload(payload: String) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val temp = if (parent != null) {
            File(parent, file.name + ".tmp")
        } else {
            File(file.absolutePath + ".tmp")
        }
        var tempFailure: Throwable? = null
        try {
            temp.writeText(payload)
            if (temp.renameTo(file)) return
        } catch (error: Throwable) {
            tempFailure = error
        }
        try {
            file.writeText(payload)
        } catch (error: Throwable) {
            tempFailure?.let { error.addSuppressed(it) }
            try {
                temp.delete()
            } catch (_: Throwable) {
            }
            throw IOException("Unable to write history file ${file.name}", error)
        }
        try {
            temp.delete()
        } catch (_: Throwable) {
        }
    }

    private companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
    }
}

fun ChatUiMessage.toStored(): StoredChatMessage = StoredChatMessage(
    id = id,
    role = role.name,
    content = content,
    reasoning = reasoning,
    truncated = truncated,
    suggestedMaxTokens = suggestedMaxTokens,
    stopped = stopped,
    error = error,
    providerLabel = providerLabel,
    actualModelId = actualModelId,
    fallbackUsed = fallbackUsed,
    sourceLabel = sourceLabel,
    attachmentName = attachmentName,
    statsElapsedMs = stats?.elapsedMs,
    statsOutputTokens = stats?.outputTokens,
    statsTokensPerSecond = stats?.tokensPerSecond,
)

fun StoredChatMessage.toUi(): ChatUiMessage = ChatUiMessage(
    id = id,
    role = ChatRole.entries.firstOrNull { it.name == role } ?: ChatRole.USER,
    content = content,
    reasoning = reasoning,
    truncated = truncated,
    suggestedMaxTokens = suggestedMaxTokens,
    stopped = stopped,
    error = error,
    providerLabel = providerLabel,
    actualModelId = actualModelId,
    fallbackUsed = fallbackUsed,
    sourceLabel = sourceLabel,
    attachmentName = attachmentName,
    stats = statsElapsedMs?.let { elapsed ->
        GenerationStats(
            elapsedMs = elapsed,
            outputTokens = statsOutputTokens ?: 0,
            tokensPerSecond = statsTokensPerSecond ?: 0.0,
        )
    },
)

fun StoredInferenceSession.summary(): InferenceSessionSummary {
    val last = messages.lastOrNull { it.content.isNotBlank() || it.error != null }
    val preview = last?.let { message ->
        message.content.ifBlank { message.error.orEmpty() }
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
    } ?: "No messages"
    return InferenceSessionSummary(
        id = id,
        title = title,
        updatedAt = updatedAt,
        messageCount = messages.size,
        preview = if (preview.length <= 60) preview else preview.take(59) + "…",
        providerLabel = providerLabel,
        selectedModelId = selectedModelId,
    )
}

fun autoSessionTitle(messages: List<ChatUiMessage>): String {
    val firstUser = messages.firstOrNull { it.role == ChatRole.USER && it.content.isNotBlank() }
    val line = firstUser?.content?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
        ?: return "Untitled session"
    return if (line.length <= 48) line else line.take(47) + "…"
}

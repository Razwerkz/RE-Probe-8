package com.redline.reprobe8.inference

import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.ContextTrimmer
import com.redline.reprobe8.llm.LlmModel
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

const val MAX_ATTACHMENT_BYTES = 64 * 1024

data class AttachedText(
    val name: String,
    val text: String,
) {
    val byteSize: Int get() = text.toByteArray(Charsets.UTF_8).size
}

sealed interface AttachmentParseResult {
    data class Success(val attachment: AttachedText) : AttachmentParseResult
    data class Failure(val message: String) : AttachmentParseResult
}

fun parseTextAttachment(
    name: String,
    bytes: ByteArray,
    maxBytes: Int = MAX_ATTACHMENT_BYTES,
): AttachmentParseResult {
    val safeName = name.trim().ifEmpty { "attachment.txt" }
    if (bytes.size > maxBytes) {
        val sizeKib = (bytes.size + 1023) / 1024
        return AttachmentParseResult.Failure(
            "Attachment is too large (${sizeKib} KiB). Maximum is ${maxBytes / 1024} KiB.",
        )
    }
    val text = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        return AttachmentParseResult.Failure("Attachment is not valid UTF-8 text.")
    }
    val binaryControl = text.any { ch ->
        ch == '\u0000' || (ch.code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t')
    }
    if (binaryControl) {
        return AttachmentParseResult.Failure(
            "Attachment looks like binary data. Only UTF-8 text, JSON or Markdown is supported.",
        )
    }
    return AttachmentParseResult.Success(AttachedText(name = safeName, text = text))
}

fun buildUserMessageContent(input: String, attachment: AttachedText?): String {
    val trimmedInput = input.trim()
    if (attachment == null) return trimmedInput
    val block = buildString {
        appendLine("Attached: ${attachment.name}")
        appendLine("```")
        appendLine(attachment.text.trimEnd())
        append("```")
    }
    return if (trimmedInput.isEmpty()) block else "$trimmedInput\n\n$block"
}

data class PreparedHistory(
    val messages: List<ChatMessage>,
    val pinnedIndices: Set<Int>,
    val messageIdByHistoryIndex: Map<Int, Long>,
)

fun prepareRequestHistory(
    uiMessages: List<ChatUiMessage>,
    systemPrompt: String,
    pinnedMessageIds: Set<Long> = emptySet(),
    excludedMessageIds: Set<Long> = emptySet(),
    excludeAssistantId: Long? = null,
): PreparedHistory {
    val history = mutableListOf(ChatMessage.system(systemPrompt))
    val pinnedIndices = mutableSetOf<Int>()
    val idByIndex = mutableMapOf<Int, Long>()
    uiMessages.forEach { message ->
        if (message.id == excludeAssistantId) return@forEach
        if (message.id in excludedMessageIds) return@forEach
        if (message.content.isEmpty()) return@forEach
        if (message.role == ChatRole.ASSISTANT && message.error != null) return@forEach
        val historyIndex = history.size
        history += ChatMessage(
            role = message.role.asChatRole(),
            content = message.content,
        )
        idByIndex[historyIndex] = message.id
        if (message.id in pinnedMessageIds) pinnedIndices += historyIndex
    }
    return PreparedHistory(
        messages = history,
        pinnedIndices = pinnedIndices,
        messageIdByHistoryIndex = idByIndex,
    )
}

data class ContextPlanEntry(
    val messageId: Long,
    val role: ChatRole,
    val preview: String,
    val included: Boolean,
    val pinned: Boolean,
    val excluded: Boolean,
)

data class ContextPlan(
    val entries: List<ContextPlanEntry>,
    val includedTokens: Int,
    val budgetTokens: Int,
    val contextLimitTokens: Int,
)

fun buildContextPlan(
    uiMessages: List<ChatUiMessage>,
    systemPrompt: String,
    model: LlmModel,
    pinnedMessageIds: Set<Long> = emptySet(),
    excludedMessageIds: Set<Long> = emptySet(),
): ContextPlan {
    val budget = (model.contextLimit - ContextTrimmer.SAFETY_MARGIN_TOKENS).coerceAtLeast(1)
    val prepared = prepareRequestHistory(
        uiMessages = uiMessages,
        systemPrompt = systemPrompt,
        pinnedMessageIds = pinnedMessageIds,
        excludedMessageIds = excludedMessageIds,
    )
    val plan = ContextTrimmer.trimWithPlan(
        messages = prepared.messages,
        modelId = model.id,
        budgetTokens = budget,
        pinnedIndices = prepared.pinnedIndices,
    )
    val includedMessageIds = plan.includedIndices.mapNotNull { prepared.messageIdByHistoryIndex[it] }.toSet()
    val entries = uiMessages.map { message ->
        val eligible = message.content.isNotEmpty() &&
            !(message.role == ChatRole.ASSISTANT && message.error != null)
        val excluded = message.id in excludedMessageIds
        ContextPlanEntry(
            messageId = message.id,
            role = message.role,
            preview = contextPreview(message),
            included = eligible && !excluded && message.id in includedMessageIds,
            pinned = message.id in pinnedMessageIds,
            excluded = excluded,
        )
    }
    return ContextPlan(
        entries = entries,
        includedTokens = ContextTrimmer.estimateTokens(plan.messages),
        budgetTokens = budget,
        contextLimitTokens = model.contextLimit,
    )
}

private fun contextPreview(message: ChatUiMessage): String {
    val source = message.content.ifBlank { message.reasoning }
    val line = source.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return "(empty)"
    return if (line.length <= 80) line else line.take(79) + "…"
}

data class ConversationSearchMatch(
    val messageIndex: Int,
    val messageId: Long,
    val snippet: String,
)

fun searchConversation(
    messages: List<ChatUiMessage>,
    query: String,
): List<ConversationSearchMatch> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return messages.mapIndexedNotNull { index, message ->
        val source = listOf(message.content, message.reasoning)
            .firstOrNull { it.contains(needle, ignoreCase = true) }
            ?: return@mapIndexedNotNull null
        val matchStart = source.indexOf(needle, ignoreCase = true)
        val start = (matchStart - 30).coerceAtLeast(0)
        val end = (matchStart + needle.length + 30).coerceAtMost(source.length)
        val snippet = buildString {
            if (start > 0) append("…")
            append(source.substring(start, end).replace('\n', ' '))
            if (end < source.length) append("…")
        }
        ConversationSearchMatch(
            messageIndex = index,
            messageId = message.id,
            snippet = snippet,
        )
    }
}

fun nextSearchMatchPosition(
    currentPosition: Int,
    matchCount: Int,
    forward: Boolean = true,
): Int {
    if (matchCount <= 0) return -1
    if (currentPosition !in 0 until matchCount) {
        return if (forward) 0 else matchCount - 1
    }
    return if (forward) {
        (currentPosition + 1) % matchCount
    } else {
        (currentPosition - 1 + matchCount) % matchCount
    }
}

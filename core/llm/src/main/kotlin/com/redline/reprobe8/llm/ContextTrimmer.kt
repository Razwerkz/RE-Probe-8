package com.redline.reprobe8.llm

fun truncatePreservingSurrogates(content: String, maxChars: Int): String {
    if (content.length <= maxChars) return content
    if (maxChars <= 0) return ""
    val end = if (Character.isHighSurrogate(content[maxChars - 1])) maxChars - 1 else maxChars
    return content.substring(0, end.coerceAtLeast(0))
}

/**
 * Keeps chat history inside the model's context window without a tokenizer:
 * estimates tokens from character length (4 chars/token) plus a small per-message
 * overhead, and trims oldest turns while preserving the system prompt, pinned
 * messages and atomic tool-call/tool-result groups.
 */
object ContextTrimmer {
    const val CHARS_PER_TOKEN = 4
    const val PER_MESSAGE_OVERHEAD_TOKENS = 4
    const val SAFETY_MARGIN_TOKENS = 512
    const val CONTEXT_4K = 4096
    const val CONTEXT_8K = 8192
    const val CONTEXT_16K = 16384
    const val GEMMA_4_E4B_MODEL_ID = "gemma-4-E4B-it-Q4_0"

    data class TrimPlan(
        val messages: List<ChatMessage>,
        val includedIndices: Set<Int>,
        val trimmedIndices: Set<Int>,
    )

    private data class IndexedMessage(val index: Int, val message: ChatMessage)

    private data class TurnGroup(val messages: MutableList<IndexedMessage> = mutableListOf())

    fun contextLimitFor(modelId: String): Int = when (modelId) {
        GEMINI_NANO_MODEL_ID -> CONTEXT_4K
        GEMMA_4_E4B_MODEL_ID -> CONTEXT_8K
        else -> CONTEXT_16K
    }

    /** Budget after reserving a safety margin so trimming stays safely under the limit. */
    fun safeContextBudgetFor(modelId: String): Int =
        (contextLimitFor(modelId) - SAFETY_MARGIN_TOKENS).coerceAtLeast(1)

    fun estimateTokens(text: String): Int =
        if (text.isEmpty()) 0 else (text.length + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN

    fun estimateMessageTokensWithoutContent(message: ChatMessage): Int {
        var tokens = PER_MESSAGE_OVERHEAD_TOKENS
        message.toolCalls.forEach { call ->
            tokens += PER_MESSAGE_OVERHEAD_TOKENS
            tokens += estimateTokens(call.id)
            tokens += estimateTokens(call.function.name)
            tokens += estimateTokens(call.function.arguments)
        }
        message.toolCallId?.takeIf { it.isNotEmpty() }?.let { tokens += estimateTokens(it) }
        return tokens
    }

    fun estimateMessageTokens(message: ChatMessage): Int =
        estimateMessageTokensWithoutContent(message) + estimateTokens(message.content)

    fun estimateTokens(messages: List<ChatMessage>): Int =
        messages.sumOf { estimateMessageTokens(it) }

    fun trim(
        messages: List<ChatMessage>,
        modelId: String,
        budgetTokens: Int = safeContextBudgetFor(modelId),
        pinnedIndices: Set<Int> = emptySet(),
    ): List<ChatMessage> = trimWithPlan(messages, modelId, budgetTokens, pinnedIndices).messages

    fun trimWithPlan(
        messages: List<ChatMessage>,
        modelId: String,
        budgetTokens: Int = safeContextBudgetFor(modelId),
        pinnedIndices: Set<Int> = emptySet(),
    ): TrimPlan {
        if (messages.isEmpty()) return TrimPlan(emptyList(), emptySet(), emptySet())
        val allIndices = messages.indices.toSet()
        if (estimateTokens(messages) <= budgetTokens) {
            return TrimPlan(messages, allIndices, emptySet())
        }

        val systemCount = messages.takeWhile { it.role == ChatMessage.ROLE_SYSTEM }.size
        val systemMessages = messages.take(systemCount)
        val systemIndices = (0 until systemCount).toList()
        val conversation = messages.drop(systemCount).mapIndexed { offset, message ->
            IndexedMessage(systemCount + offset, message)
        }
        if (conversation.isEmpty()) {
            return TrimPlan(systemMessages, systemIndices.toSet(), emptySet())
        }

        // A turn group starts at each user message. Assistant tool calls and
        // their tool replies stay attached to the turn so trimming can never
        // orphan a role:"tool" message.
        val groups = mutableListOf<TurnGroup>()
        for (message in conversation) {
            if (message.message.role == ChatMessage.ROLE_USER || groups.isEmpty()) {
                groups += TurnGroup(mutableListOf(message))
            } else {
                groups.last().messages += message
            }
        }
        val pinnedGroupIndices = groups.indices.filter { groupIndex ->
            groups[groupIndex].messages.any { it.index in pinnedIndices }
        }.toSet()

        fun flatten(groupsToKeep: List<Int>): List<IndexedMessage> =
            groupsToKeep.flatMap { groups[it].messages }

        fun estimate(groupsToKeep: List<Int>): Int =
            estimateTokens(systemMessages + flatten(groupsToKeep).map { it.message })

        val keptGroupIndices = groups.indices.toMutableList()
        while (keptGroupIndices.size > 1 && estimate(keptGroupIndices) > budgetTokens) {
            val lastGroup = keptGroupIndices.last()
            val removablePosition = keptGroupIndices.dropLast(1).indexOfFirst { groupIndex ->
                groupIndex != lastGroup && groupIndex !in pinnedGroupIndices
            }
            if (removablePosition < 0) break
            keptGroupIndices.removeAt(removablePosition)
        }

        if (estimate(keptGroupIndices) <= budgetTokens) {
            val keptMessages = flatten(keptGroupIndices)
            val included = systemIndices.toSet() + keptMessages.map { it.index }
            val result = systemMessages + keptMessages.map { it.message }
            return TrimPlan(result, included, allIndices - included)
        }

        val systemTokens = estimateTokens(systemMessages)
        var budgetLeft = budgetTokens - systemTokens
        if (budgetLeft <= 0) {
            // The system prompt alone exceeds the budget; preserve it verbatim.
            return TrimPlan(systemMessages, systemIndices.toSet(), allIndices - systemIndices.toSet())
        }

        // Reserve a guaranteed slice for the active newest user turn (up to
        // three quarters of remaining budget when the active turn is
        // oversized) before fitting older pinned groups, so an oversized
        // pinned turn can never consume the entire remaining budget and omit
        // the latest prompt. Then fit older pinned groups within the
        // unreserved budget, fit the active turn, and finally fit older
        // unpinned groups newest-first. Output is reassembled in original
        // chronological order.
        val activeGroupIndex = keptGroupIndices.last()
        val activeGroupTokens = estimateTokens(groups[activeGroupIndex].messages.map { it.message })
        val activeReserve = minOf(
            activeGroupTokens,
            budgetLeft - budgetLeft / 4,
        ).coerceAtMost(budgetLeft)
        val fittedByGroup = mutableMapOf<Int, List<IndexedMessage>>()
        fun fitGroup(groupIndex: Int) {
            val fittedGroup = fitGroupIntoBudget(groups[groupIndex].messages, budgetLeft)
            if (fittedGroup.isNotEmpty()) {
                fittedByGroup[groupIndex] = fittedGroup
                budgetLeft -= estimateTokens(fittedGroup.map { it.message })
            }
        }
        var olderPinnedBudget = (budgetLeft - activeReserve).coerceAtLeast(0)
        for (groupIndex in keptGroupIndices.asReversed()) {
            if (groupIndex == activeGroupIndex || groupIndex !in pinnedGroupIndices) continue
            val available = minOf(budgetLeft, olderPinnedBudget)
            if (available <= 0) continue
            val fittedGroup = fitGroupIntoBudget(groups[groupIndex].messages, available)
            if (fittedGroup.isNotEmpty()) {
                val consumed = estimateTokens(fittedGroup.map { it.message })
                fittedByGroup[groupIndex] = fittedGroup
                budgetLeft -= consumed
                olderPinnedBudget -= consumed
            }
        }
        fitGroup(activeGroupIndex)
        for (groupIndex in keptGroupIndices.asReversed()) {
            if (groupIndex == activeGroupIndex || groupIndex in pinnedGroupIndices) continue
            fitGroup(groupIndex)
        }
        val fitted = keptGroupIndices.flatMap { fittedByGroup[it].orEmpty() }

        val included = systemIndices.toSet() + fitted.map { it.index }
        val result = systemMessages + fitted.map { it.message }
        return TrimPlan(result, included, allIndices - included)
    }

    private fun fitGroupIntoBudget(
        group: List<IndexedMessage>,
        budgetLeft: Int,
    ): List<IndexedMessage> {
        if (group.isEmpty() || budgetLeft <= 0) return emptyList()
        if (estimateTokens(group.map { it.message }) <= budgetLeft) return group

        val mandatoryUser = group.first().takeIf { it.message.role == ChatMessage.ROLE_USER }
        val chunks = mutableListOf<List<IndexedMessage>>()
        var index = if (mandatoryUser != null) 1 else 0
        while (index < group.size) {
            val indexed = group[index]
            if (
                indexed.message.role == ChatMessage.ROLE_ASSISTANT &&
                indexed.message.toolCalls.isNotEmpty()
            ) {
                val chunk = mutableListOf(indexed)
                index++
                while (index < group.size && group[index].message.role == ChatMessage.ROLE_TOOL) {
                    chunk += group[index]
                    index++
                }
                chunks += chunk
            } else {
                chunks += listOf(indexed)
                index++
            }
        }

        fun compose(): List<IndexedMessage> =
            listOfNotNull(mandatoryUser) + chunks.flatten()

        var remaining = compose()
        while (estimateTokens(remaining.map { it.message }) > budgetLeft) {
            val oldestToolChunk = chunks.indexOfFirst { chunk ->
                chunk.any { it.message.role == ChatMessage.ROLE_TOOL || it.message.toolCalls.isNotEmpty() }
            }
            if (oldestToolChunk < 0) break
            chunks.removeAt(oldestToolChunk)
            remaining = compose()
        }
        if (estimateTokens(remaining.map { it.message }) <= budgetLeft) return remaining

        // If structural overhead alone does not fit, drop oldest non-user
        // messages first while preserving the user turn when possible.
        val messages = remaining.toMutableList()
        while (messages.sumOf { estimateMessageTokensWithoutContent(it.message) } > budgetLeft) {
            val removableIndex = messages.indexOfFirst { it.message.role != ChatMessage.ROLE_USER }
            if (removableIndex < 0) return emptyList()
            messages.removeAt(removableIndex)
        }
        if (messages.isEmpty()) return emptyList()

        val overhead = messages.sumOf { estimateMessageTokensWithoutContent(it.message) }
        var contentBudget = budgetLeft - overhead
        return messages.mapNotNull { indexed ->
            val message = indexed.message
            val contentTokens = estimateTokens(message.content)
            val allowedTokens = minOf(contentTokens, contentBudget)
            val truncatedContent = truncatePreservingSurrogates(message.content, allowedTokens * CHARS_PER_TOKEN)
            contentBudget -= estimateTokens(truncatedContent)
            if (
                message.role != ChatMessage.ROLE_USER &&
                truncatedContent.isEmpty() &&
                message.toolCalls.isEmpty()
            ) {
                null
            } else {
                IndexedMessage(indexed.index, message.copy(content = truncatedContent))
            }
        }
    }

}

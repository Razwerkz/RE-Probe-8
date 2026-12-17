package com.redline.reprobe8.llm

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

        // Fit remaining groups newest-first, keeping pinned groups intact even
        // when they push the estimate over budget.
        val fitted = mutableListOf<IndexedMessage>()
        for (groupIndex in keptGroupIndices.asReversed()) {
            val groupMessages = groups[groupIndex].messages
            val groupTokens = estimateTokens(groupMessages.map { it.message })
            val pinned = groupIndex in pinnedGroupIndices
            when {
                pinned -> {
                    fitted.addAll(0, groupMessages)
                    budgetLeft -= groupTokens
                }

                groupTokens <= budgetLeft -> {
                    fitted.addAll(0, groupMessages)
                    budgetLeft -= groupTokens
                }

                groupMessages.size == 1 -> {
                    val indexed = groupMessages[0]
                    val message = indexed.message
                    val maxContentTokens = budgetLeft - estimateMessageTokensWithoutContent(message)
                    if (maxContentTokens > 0) {
                        val allowedChars = maxContentTokens * CHARS_PER_TOKEN
                        val truncated = message.copy(content = message.content.take(allowedChars))
                        val fittedMessage = IndexedMessage(indexed.index, truncated)
                        fitted.add(0, fittedMessage)
                        budgetLeft -= estimateMessageTokens(truncated)
                    }
                }

                else -> Unit
            }
        }

        val included = systemIndices.toSet() + fitted.map { it.index }
        val result = systemMessages + fitted.map { it.message }
        return TrimPlan(result, included, allIndices - included)
    }
}

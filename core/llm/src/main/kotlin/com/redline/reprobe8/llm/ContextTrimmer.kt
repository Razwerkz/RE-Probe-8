package com.redline.reprobe8.llm

/**
 * Keeps chat history inside the model's context window without a tokenizer:
 * estimates tokens from character length (4 chars/token) plus a small per-message
 * overhead, and trims oldest user/assistant pairs while preserving the system prompt.
 */
object ContextTrimmer {
    const val CHARS_PER_TOKEN = 4
    const val PER_MESSAGE_OVERHEAD_TOKENS = 4
    const val SAFETY_MARGIN_TOKENS = 512
    const val CONTEXT_4K = 4096
    const val CONTEXT_8K = 8192
    const val CONTEXT_16K = 16384
    const val GEMMA_4_E4B_MODEL_ID = "gemma-4-E4B-it-Q4_0"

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

    fun estimateTokens(messages: List<ChatMessage>): Int =
        messages.sumOf { PER_MESSAGE_OVERHEAD_TOKENS + estimateTokens(it.content) }

    fun trim(
        messages: List<ChatMessage>,
        modelId: String,
        budgetTokens: Int = safeContextBudgetFor(modelId),
    ): List<ChatMessage> {
        if (messages.isEmpty()) return emptyList()
        if (estimateTokens(messages) <= budgetTokens) return messages

        val systemMessages = messages.takeWhile { it.role == ChatMessage.ROLE_SYSTEM }
        val conversation = messages.drop(systemMessages.size).toMutableList()

        // Drop oldest user/assistant pairs while over budget, keeping the latest turn.
        while (conversation.size > 2 && estimateTokens(systemMessages + conversation) > budgetTokens) {
            conversation.removeAt(0)
            conversation.removeAt(0)
        }

        if (estimateTokens(systemMessages + conversation) <= budgetTokens) {
            return systemMessages + conversation
        }

        val systemTokens = estimateTokens(systemMessages)
        var budgetLeft = budgetTokens - systemTokens
        if (budgetLeft <= 0) {
            // The system prompt alone exceeds the budget; preserve it verbatim.
            return systemMessages
        }

        // Fit the remaining conversation newest-first, truncating older content if needed.
        val kept = ArrayDeque<ChatMessage>()
        for (message in conversation.asReversed()) {
            val maxContentTokens = budgetLeft - PER_MESSAGE_OVERHEAD_TOKENS
            if (maxContentTokens <= 0) break
            val contentTokens = estimateTokens(message.content)
            if (contentTokens <= maxContentTokens) {
                kept.addFirst(message)
                budgetLeft -= PER_MESSAGE_OVERHEAD_TOKENS + contentTokens
            } else {
                val allowedChars = maxContentTokens * CHARS_PER_TOKEN
                val truncatedContent = message.content.take(allowedChars)
                kept.addFirst(message.copy(content = truncatedContent))
                break
            }
        }
        return systemMessages + kept
    }
}

package com.redline.reprobe8.inference

import com.redline.reprobe8.llm.ContextTrimmer
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.isGeminiNano
import java.util.Locale

const val INFERENCE_SYSTEM_PROMPT =
    "You are RE Probe 8's on-device diagnostic assistant. Answer concisely and technically."

data class PromptTemplate(
    val id: String,
    val title: String,
    val body: String,
)

val QUICK_PROMPT_TEMPLATES: List<PromptTemplate> = listOf(
    PromptTemplate(
        id = "self_diag_summary",
        title = "Summarize Self-Diagnosis snapshot",
        body = "Summarize this Self-Diagnosis snapshot. Call out failures, degraded readiness, and the top three next checks:\n\n",
    ),
    PromptTemplate(
        id = "probe_results",
        title = "Analyze probe results",
        body = "Analyze these probe results. Identify anomalies, likely causes, and the next test to run:\n\n",
    ),
    PromptTemplate(
        id = "error_next_checks",
        title = "Explain an error and suggest next checks",
        body = "Explain this error and suggest the next diagnostic checks to run:\n\n",
    ),
    PromptTemplate(
        id = "engagement_report",
        title = "Write an engagement report",
        body = "Write a concise engagement report from these findings. Include scope, evidence, impact, and recommended fixes:\n\n",
    ),
    PromptTemplate(
        id = "finding_false_positives",
        title = "Review a finding for false positives",
        body = "Review this finding for potential false positives. List what evidence confirms or contradicts it and what to retest:\n\n",
    ),
)

data class SystemPromptPreset(
    val id: String,
    val label: String,
    val instruction: String,
)

const val DEFAULT_SYSTEM_PROMPT_PRESET_ID = "diagnostic"

val SYSTEM_PROMPT_PRESETS: List<SystemPromptPreset> = listOf(
    SystemPromptPreset(
        id = DEFAULT_SYSTEM_PROMPT_PRESET_ID,
        label = "Diagnostic assistant",
        instruction = INFERENCE_SYSTEM_PROMPT,
    ),
    SystemPromptPreset(
        id = "report",
        label = "Report writer",
        instruction = "You are RE Probe 8's report writer. Produce concise, evidence-backed engagement reports with scope, findings, impact, and next steps.",
    ),
    SystemPromptPreset(
        id = "re_analyst",
        label = "Reverse-engineering analyst",
        instruction = "You are RE Probe 8's reverse-engineering analyst. Explain binary structures, protocols and tool output precisely, separating observations from inferences.",
    ),
    SystemPromptPreset(
        id = "field_operator",
        label = "Concise field operator",
        instruction = "You are RE Probe 8's concise field operator. Give short, actionable checklists and exact commands without filler.",
    ),
)

fun resolveSystemPrompt(presetId: String, customInstruction: String): String {
    val custom = customInstruction.trim()
    if (custom.isNotEmpty()) return custom
    return SYSTEM_PROMPT_PRESETS.firstOrNull { it.id == presetId }?.instruction
        ?: INFERENCE_SYSTEM_PROMPT
}

fun systemPromptPresetLabel(presetId: String): String =
    SYSTEM_PROMPT_PRESETS.firstOrNull { it.id == presetId }?.label ?: "Diagnostic assistant"

enum class ContextBudgetSeverity { OK, EXCEEDED }

data class ContextBudgetStatus(
    val severity: ContextBudgetSeverity,
    val totalTokens: Int,
    val contextLimit: Int,
    val message: String? = null,
) {
    val isExceeded: Boolean get() = severity == ContextBudgetSeverity.EXCEEDED
}

fun contextBudgetStatus(
    model: LlmModel,
    estimatedInputTokens: Int,
    maxTokens: Int,
): ContextBudgetStatus {
    val limit = model.contextLimit.coerceAtLeast(1)
    val total = estimatedInputTokens + maxTokens
    return if (total > limit) {
        ContextBudgetStatus(
            severity = ContextBudgetSeverity.EXCEEDED,
            totalTokens = total,
            contextLimit = limit,
            message = "⚠ CONTEXT BUDGET EXCEEDED — estimated $total tokens (input $estimatedInputTokens + output $maxTokens) exceeds $limit. Lower MAX_TOKENS or shorten the input.",
        )
    } else {
        ContextBudgetStatus(
            severity = ContextBudgetSeverity.OK,
            totalTokens = total,
            contextLimit = limit,
            message = null,
        )
    }
}

data class GenerationStats(
    val elapsedMs: Long,
    val outputTokens: Int,
    val tokensPerSecond: Double,
)

fun buildGenerationStats(
    startedAtMs: Long,
    finishedAtMs: Long,
    content: String,
    reasoning: String = "",
): GenerationStats {
    val elapsed = (finishedAtMs - startedAtMs).coerceAtLeast(0L)
    val outputTokens = ContextTrimmer.estimateTokens(content + reasoning)
    val seconds = elapsed.coerceAtLeast(1L) / 1000.0
    val tokensPerSecond = if (outputTokens <= 0) 0.0 else outputTokens / seconds
    return GenerationStats(
        elapsedMs = elapsed,
        outputTokens = outputTokens,
        tokensPerSecond = tokensPerSecond,
    )
}

fun formatGenerationStats(stats: GenerationStats): String =
    String.format(
        Locale.US,
        "%.1fs · %d tok · %.1f tok/s",
        stats.elapsedMs / 1000.0,
        stats.outputTokens,
        stats.tokensPerSecond,
    )

fun messageCopyText(message: ChatUiMessage): String =
    message.content.ifBlank { message.reasoning }

fun assistantProviderMetadata(message: ChatUiMessage): String? {
    if (message.role != ChatRole.ASSISTANT) return null
    val provider = message.providerLabel?.takeIf { it.isNotBlank() }
    val model = message.actualModelId?.takeIf { it.isNotBlank() }
    if (message.fallbackUsed) return "Fallback: ${provider ?: model ?: "local"}"
    if (provider == null && model == null) return null
    return when {
        provider != null && model != null && provider != model -> "$provider · $model"
        provider != null -> provider
        else -> model
    }
}

fun conversationToMarkdown(messages: List<ChatUiMessage>): String = buildString {
    messages.forEachIndexed { index, message ->
        if (index > 0) append("\n\n")
        when (message.role) {
            ChatRole.USER -> appendLine("## USER")
            ChatRole.ASSISTANT -> appendLine("## ASSISTANT")
        }
        if (message.sourceLabel != null) appendLine("From: ${message.sourceLabel}")
        if (message.reasoning.isNotBlank()) {
            appendLine("Reasoning:")
            appendLine(message.reasoning)
        }
        append(message.content)
        if (message.stopped) {
            if (message.content.isNotEmpty()) appendLine()
            append("_Stopped_")
        }
        if (message.error != null) {
            if (message.content.isNotEmpty() || message.stopped) appendLine()
            append("ERROR: ${message.error}")
        }
    }
}.trimEnd() + "\n"

fun sourceFollowUpSuggestions(sourceLabel: String?): List<PromptTemplate> {
    val source = sourceLabel?.trim().orEmpty()
    if (source.isEmpty()) return emptyList()
    return listOf(
        PromptTemplate(
            id = "source_prioritize",
            title = "Prioritize findings",
            body = "Prioritize the most important findings from this $source result. Rank them by severity and confidence:\n\n",
        ),
        PromptTemplate(
            id = "source_next_test",
            title = "Draft next test",
            body = "Draft the next safe, phone-local test to confirm or rule out these $source results:\n\n",
        ),
        PromptTemplate(
            id = "source_report",
            title = "Summarize for report",
            body = "Summarize this $source result for an engagement report, including evidence and limits:\n\n",
        ),
    )
}

fun inferenceSourceChip(sourceLabel: String): String = "From: $sourceLabel"

fun offlineEndpointText(providerInfo: LlmProviderInfo, baseUrl: String): String? {
    val url = baseUrl.trim()
    if (providerInfo.isGeminiNano || url.isEmpty()) return null
    return "Endpoint: $url"
}

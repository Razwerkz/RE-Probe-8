package com.redline.reprobe8.hacking

import com.redline.reprobe8.agent.engagement.EngagementSession
import com.redline.reprobe8.agent.engagement.EngagementStatus
import com.redline.reprobe8.agent.engagement.ToolAuthorization
import com.redline.reprobe8.agent.workspace.IntentStatus
import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.ContextTrimmer
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmToolCall
import com.redline.reprobe8.llm.toolRunBlockedReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_AGENT_ROUNDS = 3
private const val AGENT_MAX_TOKENS = 1024
private const val LARGE_CONTEXT_TOOL_RESULT_CHARS = 6_000
private const val LARGE_CONTEXT_ROUND_RESULT_CHARS = 12_000
private const val SMALL_CONTEXT_TOOL_RESULT_CHARS = 1_500
private const val SMALL_CONTEXT_ROUND_RESULT_CHARS = 3_500
private const val MAX_TOOL_CALLS_PER_ROUND = 8

data class AgentApprovalRequest(
    val tool: AgentTool,
    val call: LlmToolCall,
    val arguments: Map<String, String>,
    val target: String?,
    val scopeTargets: List<String> = emptyList(),
)

/**
 * Bounded tool-calling loop for the local Qwen3.5-4B model.
 *
 * Scope and approval decisions stay in [EngagementSession]:
 * - every call requires an APPROVED engagement,
 * - targets must be inside the approved scope,
 * - ACTIVE tools pause for a fresh human approval on every call.
 */
class HackingAgent(
    private val client: LlmClientApi,
    private val toolbox: AgentToolbox,
) {
    suspend fun run(
        session: EngagementSession,
        objective: String,
        onLog: (String) -> Unit,
        requestApproval: suspend (AgentApprovalRequest) -> Boolean,
    ): String {
        val messages = mutableListOf(
            ChatMessage.system(systemPrompt(session)),
            ChatMessage.user(objective),
        )
        val tools = toolbox.toolSpecs()
        if (tools.isEmpty()) return "No agent tools are available."
        val provider = client.providerInfo
        provider.toolRunBlockedReason?.let { return it }
        val goal = toolbox.workspace.beginRun(objective)
        onLog("GOAL ${goal.id} // ${goal.text.take(240)}")
        val modelId = provider.activeModelId
        val smallContext = provider.contextLimitTokens < 8192
        val maxToolResultChars = if (smallContext) {
            SMALL_CONTEXT_TOOL_RESULT_CHARS
        } else {
            LARGE_CONTEXT_TOOL_RESULT_CHARS
        }
        val maxRoundToolResultChars = if (smallContext) {
            SMALL_CONTEXT_ROUND_RESULT_CHARS
        } else {
            LARGE_CONTEXT_ROUND_RESULT_CHARS
        }
        val toolSchemaReserve = if (provider.contextLimitTokens <= 4096) 512 else 1024
        val inputBudgetTokens = (provider.contextLimitTokens - AGENT_MAX_TOKENS - toolSchemaReserve)
            .coerceAtLeast(512)
        var finalText = ""

        for (round in 1..MAX_AGENT_ROUNDS) {
            currentCoroutineContext().ensureActive()
            if (session.status != EngagementStatus.APPROVED) {
                val message = "Engagement is ${session.status.name.lowercase()}; stopping agent."
                onLog(message)
                return message
            }
            onLog("ROUND $round // asking $modelId")
            val request = ChatRequest(
                model = modelId,
                messages = trimForModel(messages, modelId, inputBudgetTokens),
                maxTokens = AGENT_MAX_TOKENS,
                tools = tools,
            )
            var content = ""
            var reasoningChars = 0
            var completed: ChatStreamEvent.Completed? = null
            try {
                client.streamChat(request).collect { event ->
                    when (event) {
                        is ChatStreamEvent.ProviderSelected -> Unit
                        is ChatStreamEvent.ReasoningDelta -> reasoningChars += event.text.length
                        is ChatStreamEvent.ContentDelta -> content += event.text
                        is ChatStreamEvent.ToolCallDelta -> Unit
                        is ChatStreamEvent.Completed -> completed = event
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message = "Agent request failed: ${error.message ?: error::class.simpleName}"
                onLog(message)
                return message
            }

            val completion = completed
            if (completion == null) {
                val message = "Agent stream ended without completion."
                onLog(message)
                return message
            }
            if (reasoningChars > 0) {
                onLog("REASONING // $reasoningChars chars")
            }

            val toolCalls = completion.toolCalls
            if (toolCalls.isEmpty()) {
                finalText = content.trim().ifEmpty { "Agent returned no final content." }
                onLog("AGENT // ${finalText.take(500)}")
                break
            }

            messages += ChatMessage.assistantToolCalls(toolCalls, content)
            if (content.isNotBlank()) {
                onLog("AGENT // ${content.trim().take(300)}")
            }

            var roundResultBudget = maxRoundToolResultChars
            for ((callIndex, call) in toolCalls.withIndex()) {
                currentCoroutineContext().ensureActive()
                val tool = toolbox.find(call.function.name)
                val resultText = if (tool == null) {
                    val unknown = "Unknown tool '${call.function.name}'."
                    onLog("TOOL ${call.function.name} // $unknown")
                    unknown
                } else {
                    val args = parseToolArguments(call.function.arguments)
                    val target = tool.targetArgument?.let { args[it] }
                    val tracked = tool.spec.id != FINDING_RECORD_TOOL_ID
                    val intent = if (tracked) {
                        toolbox.workspace.startIntent(
                            goalId = goal.id,
                            toolId = tool.spec.id,
                            title = tool.spec.title,
                            target = target,
                            arguments = args,
                        )
                    } else {
                        null
                    }
                    if (callIndex >= MAX_TOOL_CALLS_PER_ROUND) {
                        intent?.let {
                            toolbox.workspace.finishIntent(
                                intentId = it.id,
                                status = IntentStatus.SKIPPED,
                                resultSummary = "Too many tool calls in one response.",
                            )
                        }
                        val skipped = "Skipped: too many tool calls in one response."
                        onLog("TOOL ${tool.spec.id} // $skipped")
                        skipped
                    } else {
                        when (val authorization = session.authorizeTool(tool.spec, target)) {
                            is ToolAuthorization.Denied -> {
                                val denied = "Denied: ${authorization.reason}"
                                intent?.let {
                                    toolbox.workspace.finishIntent(
                                        intentId = it.id,
                                        status = IntentStatus.DENIED,
                                        resultSummary = denied,
                                    )
                                }
                                onLog("TOOL ${tool.spec.id} // $denied")
                                denied
                            }

                            is ToolAuthorization.Allowed -> executeTool(tool, args, onLog, intent?.id)

                            is ToolAuthorization.NeedsApproval -> {
                                val approved = requestApproval(
                                    AgentApprovalRequest(
                                        tool = tool,
                                        call = call,
                                        arguments = args,
                                        target = target,
                                        scopeTargets = session.scope.targets,
                                    ),
                                )
                                if (!approved) {
                                    intent?.let {
                                        toolbox.workspace.finishIntent(
                                            intentId = it.id,
                                            status = IntentStatus.REJECTED,
                                            resultSummary = "Operator rejected this tool call.",
                                        )
                                    }
                                    onLog("TOOL ${tool.spec.id} // rejected by operator")
                                    "Operator rejected this tool call."
                                } else if (session.approveToolCall(tool.spec.id, target)) {
                                    when (session.authorizeTool(tool.spec, target)) {
                                        is ToolAuthorization.Allowed -> executeTool(tool, args, onLog, intent?.id)
                                        is ToolAuthorization.Denied -> {
                                            intent?.let {
                                                toolbox.workspace.finishIntent(
                                                    intentId = it.id,
                                                    status = IntentStatus.DENIED,
                                                    resultSummary = "Approval could not be applied to this target.",
                                                )
                                            }
                                            "Approval could not be applied to this target."
                                        }
                                        is ToolAuthorization.NeedsApproval -> {
                                            intent?.let {
                                                toolbox.workspace.finishIntent(
                                                    intentId = it.id,
                                                    status = IntentStatus.REJECTED,
                                                    resultSummary = "Approval was not applied.",
                                                )
                                            }
                                            "Approval was not applied."
                                        }
                                    }
                                } else {
                                    intent?.let {
                                        toolbox.workspace.finishIntent(
                                            intentId = it.id,
                                            status = IntentStatus.REJECTED,
                                            resultSummary = "Approval could not be recorded.",
                                        )
                                    }
                                    onLog("TOOL ${tool.spec.id} // approval could not be recorded")
                                    "Approval could not be recorded."
                                }
                            }
                        }
                    }
                }
                val (capped, consumed) = capToolResultForModel(resultText, roundResultBudget, maxToolResultChars)
                roundResultBudget = (roundResultBudget - consumed).coerceAtLeast(0)
                messages += ChatMessage.tool(call.id, capped)
            }

            finalText = content.trim().ifEmpty { "Tool results recorded." }
            if (round == MAX_AGENT_ROUNDS) {
                onLog("ROUND LIMIT REACHED // $MAX_AGENT_ROUNDS")
            }
        }
        return finalText
    }

    private fun capToolResultForModel(
        text: String,
        remainingBudget: Int,
        maxToolResultChars: Int,
    ): Pair<String, Int> {
        if (remainingBudget <= 0) {
            return "[tool result omitted: per-round output limit reached]" to 0
        }
        val limit = minOf(maxToolResultChars, remainingBudget)
        if (text.length <= limit) return text to text.length
        val omitted = text.length - limit
        return (text.take(limit) + "\n… [truncated $omitted chars]") to limit
    }

    /**
     * Keeps tool-call groups atomic while trimming history for the 16k context,
     * so an assistant tool_calls message is never separated from its tool replies.
     */
    private fun trimForModel(
        messages: List<ChatMessage>,
        modelId: String,
        budget: Int,
    ): List<ChatMessage> {
        if (ContextTrimmer.estimateTokens(messages) <= budget) return messages.toList()
        val system = messages.takeWhile { it.role == ChatMessage.ROLE_SYSTEM }
        val rest = messages.drop(system.size)
        val objective = rest.firstOrNull()?.takeIf { it.role == ChatMessage.ROLE_USER }
        val tail = if (objective != null) rest.drop(1) else rest
        val groups = mutableListOf<List<ChatMessage>>()
        var index = 0
        while (index < tail.size) {
            val message = tail[index]
            if (message.role == ChatMessage.ROLE_ASSISTANT && message.toolCalls.isNotEmpty()) {
                var end = index + 1
                while (end < tail.size && tail[end].role == ChatMessage.ROLE_TOOL) end++
                groups += tail.subList(index, end)
                index = end
            } else {
                groups += listOf(message)
                index++
            }
        }
        val kept = ArrayDeque<List<ChatMessage>>()
        var used = ContextTrimmer.estimateTokens(system + listOfNotNull(objective))
        for (group in groups.asReversed()) {
            val cost = ContextTrimmer.estimateTokens(group)
            if (used + cost <= budget) {
                kept.addFirst(group)
                used += cost
            } else {
                break
            }
        }
        val rebuilt = system + listOfNotNull(objective) + kept.flatten()
        return ContextTrimmer.trim(rebuilt, modelId, budget)
    }

    private suspend fun executeTool(
        tool: AgentTool,
        args: Map<String, String>,
        onLog: (String) -> Unit,
        intentId: String?,
    ): String {
        val argsSummary = args.entries.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { "{}" }
        onLog("TOOL ${tool.spec.id} // $argsSummary")
        val result = try {
            tool.execute(args)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            "Tool failed: ${error.message ?: error::class.simpleName}"
        }
        currentCoroutineContext().ensureActive()
        if (intentId != null && tool.spec.id != FINDING_RECORD_TOOL_ID) {
            toolbox.workspace.recordToolResult(intentId, tool.spec.id, args, result)
        }
        val preview = result.lineSequence().firstOrNull()?.take(220) ?: "ok"
        onLog("RESULT ${tool.spec.id} // $preview")
        return result
    }

    private fun systemPrompt(session: EngagementSession): String = buildString {
        append("You are RE Probe 8's local authorized security workbench agent. ")
        append("Approved engagement scope targets: ")
        append(session.scope.targets.joinToString(", "))
        append(". Use the provided tools for facts instead of guessing. ")
        append("Each tool call is tracked as an intent and its result becomes evidence and a fact. ")
        append("Use finding.record after collecting tool evidence to persist any evidence-backed finding. ")
        append("Only target hosts, addresses or devices within the approved scope. ")
        append("Active tools that require explicit operator approval per call: ")
        append("net.tcp_probe, net.http_probe, net.banner_probe, net.tls_probe, net.port_inventory, ble.gatt. ")
        append("Keep reasoning short and finish with a concise technical summary of observed results. ")
        append("Do not claim a result that no tool returned.")
    }
}

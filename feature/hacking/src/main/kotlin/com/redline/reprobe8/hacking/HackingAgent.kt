package com.redline.reprobe8.hacking

import com.redline.reprobe8.agent.engagement.EngagementSession
import com.redline.reprobe8.agent.engagement.ToolAuthorization
import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmToolCall
import kotlinx.coroutines.CancellationException

const val HACKING_AGENT_MODEL_ID = "Qwen3.5-4B-IQ4_NL"
private const val MAX_AGENT_ROUNDS = 3

data class AgentApprovalRequest(
    val tool: AgentTool,
    val call: LlmToolCall,
    val arguments: Map<String, String>,
    val target: String?,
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
        var finalText = ""

        for (round in 1..MAX_AGENT_ROUNDS) {
            onLog("ROUND $round // asking $HACKING_AGENT_MODEL_ID")
            val request = ChatRequest(
                model = HACKING_AGENT_MODEL_ID,
                messages = messages.toList(),
                maxTokens = 1024,
                tools = tools,
            )
            var content = ""
            var reasoningChars = 0
            var completed: ChatStreamEvent.Completed? = null
            try {
                client.streamChat(request).collect { event ->
                    when (event) {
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

            for (call in toolCalls) {
                val tool = toolbox.find(call.function.name)
                if (tool == null) {
                    val resultText = "Unknown tool '${call.function.name}'."
                    onLog("TOOL ${call.function.name} // $resultText")
                    messages += ChatMessage.tool(call.id, resultText)
                    continue
                }
                val args = parseToolArguments(call.function.arguments)
                val target = tool.targetArgument?.let { args[it] }
                val resultText = when (val authorization = session.authorizeTool(tool.spec, target)) {
                    is ToolAuthorization.Denied -> {
                        val denied = "Denied: ${authorization.reason}"
                        onLog("TOOL ${tool.spec.id} // $denied")
                        denied
                    }

                    is ToolAuthorization.Allowed -> executeTool(tool, args, onLog)

                    is ToolAuthorization.NeedsApproval -> {
                        val approved = requestApproval(
                            AgentApprovalRequest(
                                tool = tool,
                                call = call,
                                arguments = args,
                                target = target,
                            ),
                        )
                        if (!approved) {
                            onLog("TOOL ${tool.spec.id} // rejected by operator")
                            "Operator rejected this tool call."
                        } else if (session.approveToolCall(tool.spec.id, target)) {
                            when (session.authorizeTool(tool.spec, target)) {
                                is ToolAuthorization.Allowed -> executeTool(tool, args, onLog)
                                is ToolAuthorization.Denied -> "Approval could not be applied to this target."
                                is ToolAuthorization.NeedsApproval -> "Approval was not applied."
                            }
                        } else {
                            "Approval could not be recorded."
                        }
                    }
                }
                messages += ChatMessage.tool(call.id, resultText)
            }

            finalText = content.trim().ifEmpty { "Tool results recorded." }
            if (round == MAX_AGENT_ROUNDS) {
                onLog("ROUND LIMIT REACHED // $MAX_AGENT_ROUNDS")
            }
        }
        return finalText
    }

    private suspend fun executeTool(
        tool: AgentTool,
        args: Map<String, String>,
        onLog: (String) -> Unit,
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
        val preview = result.lineSequence().firstOrNull()?.take(220) ?: "ok"
        onLog("RESULT ${tool.spec.id} // $preview")
        return result
    }

    private fun systemPrompt(session: EngagementSession): String = buildString {
        append("You are RE Probe 8's local authorized security workbench agent. ")
        append("Approved engagement scope targets: ")
        append(session.scope.targets.joinToString(", "))
        append(". Use the provided tools for facts instead of guessing. ")
        append("Only target hosts, addresses or devices within the approved scope. ")
        append("net.tcp_probe and ble.gatt are active tools and require explicit operator approval per call. ")
        append("Keep reasoning short and finish with a concise technical summary of observed results. ")
        append("Do not claim a result that no tool returned.")
    }
}

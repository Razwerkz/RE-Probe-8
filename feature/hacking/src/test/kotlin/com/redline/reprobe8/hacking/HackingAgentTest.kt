package com.redline.reprobe8.hacking

import com.redline.reprobe8.agent.engagement.EngagementScope
import com.redline.reprobe8.agent.engagement.EngagementSession
import com.redline.reprobe8.agent.tools.ProbeToolSpec
import com.redline.reprobe8.agent.tools.ToolAvailability
import com.redline.reprobe8.agent.tools.ToolRisk
import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmFunctionCall
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmToolCall
import com.redline.reprobe8.llm.ServerStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HackingAgentTest {

    private class ScriptedClient(
        private val script: ArrayDeque<List<ChatStreamEvent>>,
    ) : LlmClientApi {
        val requests = mutableListOf<ChatRequest>()
        var failWith: Exception? = null

        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = emptyFlow()
        override suspend fun checkHealth(): ServerStatus = ServerStatus.ONLINE
        override suspend fun fetchModels(): List<LlmModel> = emptyList()
        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = flow {
            requests += request
            failWith?.let { throw it }
            val events = script.removeFirstOrNull() ?: error("No scripted response")
            events.forEach { emit(it) }
        }
        override fun close() = Unit
    }

    private fun tool(
        id: String,
        risk: ToolRisk = ToolRisk.READ_ONLY,
        targetArgument: String? = null,
        executed: MutableList<Map<String, String>>,
        result: String = "$id-ok",
        fail: Boolean = false,
    ): AgentTool = AgentTool(
        spec = ProbeToolSpec(
            id = id,
            title = id,
            description = "test tool",
            risk = risk,
            availability = ToolAvailability.AVAILABLE,
            requiredPermissions = emptyList(),
            inputHint = "",
        ),
        schema = AgentToolbox.objectSchema(emptyMap()),
        targetArgument = targetArgument,
        execute = { args ->
            executed += args
            if (fail) error("boom") else result
        },
    )

    private fun toolCall(
        id: String,
        args: String = "{}",
        callId: String = "call_1",
    ): ChatStreamEvent = ChatStreamEvent.Completed(
        finishReason = "tool_calls",
        contentChars = 0,
        reasoningChars = 0,
        truncated = false,
        toolCalls = listOf(
            LlmToolCall(id = callId, function = LlmFunctionCall(name = id, arguments = args)),
        ),
    )

    private fun text(content: String): List<ChatStreamEvent> = listOf(
        ChatStreamEvent.ContentDelta(content),
        ChatStreamEvent.Completed(
            finishReason = "stop",
            contentChars = content.length,
            reasoningChars = 0,
            truncated = false,
        ),
    )

    private fun approvedSession(): EngagementSession = EngagementSession.create(
        EngagementScope(
            targets = listOf("127.0.0.1", "AA:BB:CC:DD:EE:FF"),
            authorizationRef = "AUTH-1",
        ),
    )!!.apply {
        submitForApproval()
        approve()
    }

    @Test
    fun `read only tool executes and its result is fed back to the model`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("selfdiag.snapshot")),
                    text("final summary"),
                ),
            ),
        )
        val toolbox = AgentToolbox(listOf(tool("selfdiag.snapshot", executed = executed, result = "snapshot-ok")))
        val agent = HackingAgent(client, toolbox)
        val logs = mutableListOf<String>()
        var approvalCalls = 0

        val result = agent.run(
            session = approvedSession(),
            objective = "check readiness",
            onLog = { logs += it },
            requestApproval = {
                approvalCalls++
                true
            },
        )

        assertEquals("final summary", result)
        assertEquals(1, executed.size)
        assertEquals(0, approvalCalls)
        assertEquals(2, client.requests.size)
        val first = client.requests[0]
        assertEquals(HACKING_AGENT_MODEL_ID, first.model)
        assertEquals(listOf("selfdiag.snapshot"), first.tools.map { it.function.name })
        assertTrue(first.messages.first().role == ChatMessage.ROLE_SYSTEM)
        assertTrue(first.messages.first().content.contains("127.0.0.1"))

        val second = client.requests[1]
        val toolMessage = second.messages.last()
        assertEquals(ChatMessage.ROLE_TOOL, toolMessage.role)
        assertEquals("call_1", toolMessage.toolCallId)
        assertEquals("snapshot-ok", toolMessage.content)
        assertTrue(second.messages.any { message -> message.toolCalls.isNotEmpty() })
        assertTrue(logs.any { it.contains("ROUND 1") })
        assertTrue(logs.any { it.contains("RESULT selfdiag.snapshot // snapshot-ok") })
    }

    @Test
    fun `active tool asks for approval and denial prevents execution`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("net.tcp_probe", """{"host":"127.0.0.1","port":8080}""", "call_active")),
                    text("done"),
                ),
            ),
        )
        val toolbox = AgentToolbox(
            listOf(tool("net.tcp_probe", ToolRisk.ACTIVE, "host", executed)),
        )
        val agent = HackingAgent(client, toolbox)
        val approvalRequests = mutableListOf<AgentApprovalRequest>()

        val result = agent.run(
            session = approvedSession(),
            objective = "probe",
            onLog = {},
            requestApproval = {
                approvalRequests += it
                false
            },
        )

        assertEquals("done", result)
        assertEquals(1, approvalRequests.size)
        assertEquals("net.tcp_probe", approvalRequests[0].tool.spec.id)
        assertEquals("127.0.0.1", approvalRequests[0].target)
        assertEquals("8080", approvalRequests[0].arguments["port"])
        assertTrue(executed.isEmpty())
        val toolMessage = client.requests[1].messages.last()
        assertEquals("Operator rejected this tool call.", toolMessage.content)
    }

    @Test
    fun `approved active tool call is single use and re-prompts on the next call`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("net.tcp_probe", """{"host":"127.0.0.1","port":8080}""", "call_1")),
                    listOf(toolCall("net.tcp_probe", """{"host":"127.0.0.1","port":8080}""", "call_2")),
                    text("complete"),
                ),
            ),
        )
        val toolbox = AgentToolbox(
            listOf(tool("net.tcp_probe", ToolRisk.ACTIVE, "host", executed, result = "reachable")),
        )
        val agent = HackingAgent(client, toolbox)
        val approvals = mutableListOf<Boolean>()
        val logs = mutableListOf<String>()

        val result = agent.run(
            session = approvedSession(),
            objective = "probe twice",
            onLog = { logs += it },
            requestApproval = {
                val approve = approvals.size == 0
                approvals += approve
                approve
            },
        )

        assertEquals("complete", result)
        assertEquals(listOf(true, false), approvals)
        assertEquals(1, executed.size)
        assertEquals("reachable", client.requests[1].messages.last().content)
        assertEquals("Operator rejected this tool call.", client.requests[2].messages.last().content)
        assertTrue(logs.any { it.contains("rejected by operator") })
    }

    @Test
    fun `out of scope target is denied before approval`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("net.tcp_probe", """{"host":"10.0.0.9","port":22}""")),
                    text("done"),
                ),
            ),
        )
        val toolbox = AgentToolbox(
            listOf(tool("net.tcp_probe", ToolRisk.ACTIVE, "host", executed)),
        )
        val agent = HackingAgent(client, toolbox)
        var approvalCalls = 0

        agent.run(
            session = approvedSession(),
            objective = "probe out of scope",
            onLog = {},
            requestApproval = {
                approvalCalls++
                true
            },
        )

        assertEquals(0, approvalCalls)
        assertTrue(executed.isEmpty())
        val message = client.requests[1].messages.last().content
        assertTrue(message.contains("Denied"))
        assertTrue(message.contains("outside the approved engagement scope"))
    }

    @Test
    fun `unapproved engagement denies every tool`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("selfdiag.snapshot")),
                    text("done"),
                ),
            ),
        )
        val session = EngagementSession.create(
            EngagementScope(listOf("127.0.0.1"), "AUTH-1"),
        )!!.apply { submitForApproval() }
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = executed))),
        )

        agent.run(session, "check", {}, { true })

        assertTrue(executed.isEmpty())
        val message = client.requests[1].messages.last().content
        assertTrue(message.contains("Denied"))
        assertTrue(message.contains("awaiting_approval"))
    }

    @Test
    fun `aborting during approval rejects the call`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val session = approvedSession()
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("net.tcp_probe", """{"host":"127.0.0.1","port":443}""")),
                    text("done"),
                ),
            ),
        )
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("net.tcp_probe", ToolRisk.ACTIVE, "host", executed))),
        )

        agent.run(
            session = session,
            objective = "probe",
            onLog = {},
            requestApproval = {
                session.abort()
                true
            },
        )

        assertTrue(executed.isEmpty())
        val message = client.requests[1].messages.last().content
        assertTrue(message.contains("Approval could not be recorded"))
    }

    @Test
    fun `unknown tools and thrown tool errors are surfaced as text`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("nope.tool", callId = "call_unknown")),
                    listOf(toolCall("selfdiag.snapshot", callId = "call_fail")),
                    text("recovered"),
                ),
            ),
        )
        val agent = HackingAgent(
            client,
            AgentToolbox(
                listOf(tool("selfdiag.snapshot", executed = executed, fail = true)),
            ),
        )

        val result = agent.run(approvedSession(), "test errors", {}, { true })

        assertEquals("recovered", result)
        assertEquals(1, executed.size)
        assertTrue(
            client.requests[1].messages.last().content.contains("Unknown tool 'nope.tool'"),
        )
        assertTrue(
            client.requests[2].messages.last().content.contains("Tool failed: boom"),
        )
    }

    @Test
    fun `loop stops after three tool rounds`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("selfdiag.snapshot", callId = "c1")),
                    listOf(toolCall("selfdiag.snapshot", callId = "c2")),
                    listOf(toolCall("selfdiag.snapshot", callId = "c3")),
                    text("never reached"),
                ),
            ),
        )
        val logs = mutableListOf<String>()
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = executed))),
        )

        val result = agent.run(approvedSession(), "loop", { logs += it }, { true })

        assertEquals(3, client.requests.size)
        assertEquals(3, executed.size)
        assertEquals("Tool results recorded.", result)
        assertTrue(logs.any { it.contains("ROUND LIMIT REACHED // 3") })
    }

    @Test
    fun `stream failure and missing completion return an error string`() = runTest {
        val failing = ScriptedClient(ArrayDeque(listOf(text("unused")))).apply {
            failWith = IllegalStateException("socket closed")
        }
        val toolbox = AgentToolbox(emptyList())
        val emptyToolbox = HackingAgent(
            failing,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = mutableListOf()))),
        )

        val failed = emptyToolbox.run(approvedSession(), "x", {}, { true })
        assertTrue(failed.contains("Agent request failed: socket closed"))

        val missing = ScriptedClient(ArrayDeque(listOf(listOf(ChatStreamEvent.ContentDelta("partial")))))
        val missingAgent = HackingAgent(
            missing,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = mutableListOf()))),
        )
        val noCompletion = missingAgent.run(approvedSession(), "x", {}, { true })
        assertTrue(noCompletion.contains("without completion"))

        val noTools = HackingAgent(failing, toolbox).run(approvedSession(), "x", {}, { true })
        assertTrue(noTools.contains("No agent tools"))
        assertFalse(toolbox.toolSpecs().isNotEmpty())
    }
}

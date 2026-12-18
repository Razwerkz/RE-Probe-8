package com.redline.reprobe8.hacking

import com.redline.reprobe8.agent.engagement.EngagementScope
import com.redline.reprobe8.agent.engagement.EngagementSession
import com.redline.reprobe8.agent.tools.ProbeToolSpec
import com.redline.reprobe8.agent.tools.ToolAvailability
import com.redline.reprobe8.agent.tools.ToolRisk
import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.ContextTrimmer
import com.redline.reprobe8.llm.GEMINI_NANO_MODEL_ID
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmFunctionCall
import com.redline.reprobe8.llm.LOCAL_LLM_PROVIDER_INFO
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.LlmToolCall
import com.redline.reprobe8.llm.ServerStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HackingAgentTest {

    private class ScriptedClient(
        private val script: ArrayDeque<List<ChatStreamEvent>>,
        override val providerInfo: LlmProviderInfo = LOCAL_LLM_PROVIDER_INFO,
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
    fun `system prompt lists every active tool`() = runTest {
        val client = ScriptedClient(ArrayDeque(listOf(text("ok"))))
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = mutableListOf()))),
        )

        val result = agent.run(approvedSession(), "check", {}, { true })

        assertEquals("ok", result)
        val system = client.requests.single().messages.first().content
        listOf(
            "net.tcp_probe",
            "net.http_probe",
            "net.banner_probe",
            "net.tls_probe",
            "net.port_inventory",
            "ble.gatt",
        ).forEach { toolId ->
            assertTrue("system prompt must mention $toolId", system.contains(toolId))
        }
    }

    @Test
    fun `cancelled run does not record stale tool result after tool returns`() = runTest {
        val workspace = EngagementWorkspace()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slowTool = AgentTool(
            spec = ProbeToolSpec(
                id = "selfdiag.snapshot",
                title = "Slow tool",
                description = "test",
                risk = ToolRisk.READ_ONLY,
                availability = ToolAvailability.AVAILABLE,
                requiredPermissions = emptyList(),
                inputHint = "",
            ),
            schema = AgentToolbox.objectSchema(emptyMap()),
            execute = {
                started.complete(Unit)
                withContext(NonCancellable) { release.await() }
                "late-result"
            },
        )
        val toolbox = AgentToolbox(listOf(slowTool), workspace)
        val client = ScriptedClient(
            ArrayDeque(listOf(listOf(toolCall("selfdiag.snapshot")))),
        )
        val agent = HackingAgent(client, toolbox)
        val job = launch {
            agent.run(approvedSession(), "cancel me", {}, { true })
        }

        started.await()
        job.cancel()
        release.complete(Unit)
        job.join()

        val snapshot = workspace.snapshot()
        assertTrue("no fact should be recorded after cancellation", snapshot.facts.isEmpty())
        assertTrue("no evidence should be recorded after cancellation", snapshot.evidence.isEmpty())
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
        assertEquals(LOCAL_LLM_PROVIDER_INFO.activeModelId, first.model)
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
        assertEquals(1, toolbox.workspace.evidenceSnapshot().size)
        assertTrue(toolbox.workspace.evidenceSnapshot().single().summary.contains("snapshot-ok"))
        val snapshot = toolbox.workspace.snapshot()
        assertEquals(1, snapshot.goals.size)
        assertEquals(1, snapshot.intents.size)
        assertEquals(1, snapshot.facts.size)
        assertEquals("selfdiag.snapshot", snapshot.intents.single().toolId)
        assertEquals("selfdiag.snapshot", snapshot.facts.single().toolId)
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
    fun `unapproved engagement stops before asking the model`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val client = ScriptedClient(ArrayDeque(emptyList()))
        val session = EngagementSession.create(
            EngagementScope(listOf("127.0.0.1"), "AUTH-1"),
        )!!.apply { submitForApproval() }
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = executed))),
        )
        var approvalCalls = 0

        val result = agent.run(session, "check", {}, {
            approvalCalls++
            true
        })

        assertTrue(client.requests.isEmpty())
        assertTrue(executed.isEmpty())
        assertEquals(0, approvalCalls)
        assertTrue(result.contains("awaiting_approval"))
        assertTrue(result.contains("stopping agent"))
    }

    @Test
    fun `aborting during approval rejects the call and stops the loop`() = runTest {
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
        val logs = mutableListOf<String>()

        val result = agent.run(
            session = session,
            objective = "probe",
            onLog = { logs += it },
            requestApproval = {
                session.abort()
                true
            },
        )

        assertTrue(executed.isEmpty())
        assertEquals(1, client.requests.size)
        assertTrue(result.contains("aborted"))
        assertTrue(result.contains("stopping agent"))
        assertTrue(logs.any { it.contains("approval could not be recorded") })
    }

    @Test
    fun `malformed active tool arguments are denied without asking for approval`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("net.tcp_probe", "not-json", "call_bad")),
                    text("done"),
                ),
            ),
        )
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("net.tcp_probe", ToolRisk.ACTIVE, "host", executed))),
        )
        var approvalCalls = 0

        agent.run(approvedSession(), "probe", {}, {
            approvalCalls++
            true
        })

        assertEquals(0, approvalCalls)
        assertTrue(executed.isEmpty())
        val message = client.requests[1].messages.last().content
        assertTrue(message.contains("Denied"))
        assertTrue(message.contains("explicit in-scope target"))
    }

    @Test
    fun `multiple active calls in one response each require approval`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val multiCall = ChatStreamEvent.Completed(
            finishReason = "tool_calls",
            contentChars = 0,
            reasoningChars = 0,
            truncated = false,
            toolCalls = listOf(
                LlmToolCall(
                    id = "call_1",
                    function = LlmFunctionCall(
                        name = "net.tcp_probe",
                        arguments = """{"host":"127.0.0.1","port":8080}""",
                    ),
                ),
                LlmToolCall(
                    id = "call_2",
                    function = LlmFunctionCall(
                        name = "net.tcp_probe",
                        arguments = """{"host":"127.0.0.1","port":8081}""",
                    ),
                ),
            ),
        )
        val client = ScriptedClient(ArrayDeque(listOf(listOf(multiCall), text("done"))))
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("net.tcp_probe", ToolRisk.ACTIVE, "host", executed))),
        )
        val requests = mutableListOf<AgentApprovalRequest>()

        val result = agent.run(
            session = approvedSession(),
            objective = "two probes",
            onLog = {},
            requestApproval = {
                requests += it
                requests.size == 1
            },
        )

        assertEquals("done", result)
        assertEquals(2, requests.size)
        assertTrue(requests[0].scopeTargets.contains("127.0.0.1"))
        assertTrue(requests[1].scopeTargets.contains("127.0.0.1"))
        assertEquals(1, executed.size)
        val messages = client.requests[1].messages
        assertEquals("net.tcp_probe-ok", messages[messages.size - 2].content)
        assertEquals("Operator rejected this tool call.", messages.last().content)
    }

    @Test
    fun `oversized tool results are capped before being fed back to the model`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val big = "A".repeat(20_000)
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("selfdiag.snapshot")),
                    text("done"),
                ),
            ),
        )
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = executed, result = big))),
        )

        val result = agent.run(approvedSession(), "big", {}, { true })

        assertEquals("done", result)
        val toolMessage = client.requests[1].messages.last()
        assertTrue(toolMessage.content.length < 6_200)
        assertTrue(toolMessage.content.startsWith("A".repeat(6_000)))
        assertTrue(toolMessage.content.contains("truncated 14000 chars"))
    }

    @Test
    fun `oversized objective is trimmed to the model context budget`() = runTest {
        val client = ScriptedClient(ArrayDeque(listOf(text("ok"))))
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = mutableListOf()))),
        )

        val result = agent.run(approvedSession(), "x".repeat(100_000), {}, { true })

        assertEquals("ok", result)
        val sent = client.requests.single().messages
        assertTrue(
            ContextTrimmer.estimateTokens(sent) <=
                ContextTrimmer.safeContextBudgetFor(LOCAL_LLM_PROVIDER_INFO.activeModelId),
        )
        assertTrue(sent.first().content.contains("authorized security workbench agent"))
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

    @Test
    fun `nano provider uses model id and tighter tool result caps`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val big = "B".repeat(5000)
        val nanoInfo = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 4096,
            toolCallingSupported = true,
        )
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("selfdiag.snapshot")),
                    text("done"),
                ),
            ),
            providerInfo = nanoInfo,
        )
        val logs = mutableListOf<String>()
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = executed, result = big))),
        )

        val result = agent.run(approvedSession(), "summarize readiness", { logs += it }, { true })

        assertEquals("done", result)
        assertEquals(GEMINI_NANO_MODEL_ID, client.requests[0].model)
        assertEquals(GEMINI_NANO_MODEL_ID, client.requests[1].model)
        assertTrue(logs.any { it.contains("asking gemini-nano") })
        val toolMessage = client.requests[1].messages.last().content
        assertTrue(toolMessage.startsWith("B".repeat(1500)))
        assertTrue(toolMessage.contains("truncated 3500 chars"))
        assertTrue(toolMessage.length < 1600)
    }

    @Test
    fun `nano provider trims oversized objective to input budget`() = runTest {
        val nanoInfo = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 4096,
            toolCallingSupported = true,
        )
        val client = ScriptedClient(ArrayDeque(listOf(text("ok"))), providerInfo = nanoInfo)
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = mutableListOf()))),
        )

        val result = agent.run(approvedSession(), "x".repeat(50_000), {}, { true })

        assertEquals("ok", result)
        val sent = client.requests.single()
        assertEquals(GEMINI_NANO_MODEL_ID, sent.model)
        assertTrue(ContextTrimmer.estimateTokens(sent.messages) <= 4096 - 1024 - 512)
        assertTrue(sent.messages.first().content.contains("authorized security workbench agent"))
    }

    @Test
    fun `provider without tool calling refuses the run before any request`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val client = ScriptedClient(
            script = ArrayDeque(emptyList()),
            providerInfo = LlmProviderInfo(
                id = "gemini-nano",
                label = "Gemini Nano (AICore)",
                activeModelId = GEMINI_NANO_MODEL_ID,
                contextLimitTokens = 4096,
                toolCallingSupported = false,
            ),
        )
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = executed))),
        )

        val result = agent.run(approvedSession(), "run", {}, { true })

        assertTrue(result.contains("tool calling"))
        assertTrue(result.contains("Settings"))
        assertTrue(client.requests.isEmpty())
        assertTrue(executed.isEmpty())
    }

    @Test
    fun `provider availability states block the run with distinct guidance`() = runTest {
        val cases = listOf(
            LlmProviderAvailability.DOWNLOADABLE to "downloadable",
            LlmProviderAvailability.DOWNLOADING to "downloading",
            LlmProviderAvailability.UNAVAILABLE to "unavailable",
        )
        for ((availability, expectedText) in cases) {
            val executed = mutableListOf<Map<String, String>>()
            val client = ScriptedClient(
                script = ArrayDeque(emptyList()),
                providerInfo = LlmProviderInfo(
                    id = "gemini-nano",
                    label = "Gemini Nano (AICore)",
                    activeModelId = GEMINI_NANO_MODEL_ID,
                    contextLimitTokens = 4096,
                    toolCallingSupported = false,
                    availability = availability,
                ),
            )
            val agent = HackingAgent(
                client,
                AgentToolbox(listOf(tool("selfdiag.snapshot", executed = executed))),
            )

            val result = agent.run(approvedSession(), "run", {}, { true })

            assertTrue(result.contains(expectedText))
            assertTrue(result.contains("Settings"))
            assertFalse(result.contains("tool calling"))
            assertTrue(client.requests.isEmpty())
            assertTrue(executed.isEmpty())
        }
    }

    @Test
    fun `nano runtime 32768 provider keeps large tool result caps`() = runTest {
        val executed = mutableListOf<Map<String, String>>()
        val big = "C".repeat(20_000)
        val nanoInfo = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 32_768,
            toolCallingSupported = true,
        )
        val client = ScriptedClient(
            ArrayDeque(
                listOf(
                    listOf(toolCall("selfdiag.snapshot")),
                    text("done"),
                ),
            ),
            providerInfo = nanoInfo,
        )
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = executed, result = big))),
        )

        val result = agent.run(approvedSession(), "summarize readiness", {}, { true })

        assertEquals("done", result)
        val toolMessage = client.requests[1].messages.last().content
        assertTrue(toolMessage.startsWith("C".repeat(6000)))
        assertTrue(toolMessage.contains("truncated 14000 chars"))
    }

    @Test
    fun `nano runtime 32768 provider reserves output and schema budget`() = runTest {
        val nanoInfo = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 32_768,
            toolCallingSupported = true,
        )
        val client = ScriptedClient(ArrayDeque(listOf(text("ok"))), providerInfo = nanoInfo)
        val agent = HackingAgent(
            client,
            AgentToolbox(listOf(tool("selfdiag.snapshot", executed = mutableListOf()))),
        )

        val result = agent.run(approvedSession(), "z".repeat(200_000), {}, { true })

        assertEquals("ok", result)
        val sent = client.requests.single()
        assertEquals(GEMINI_NANO_MODEL_ID, sent.model)
        assertTrue(ContextTrimmer.estimateTokens(sent.messages) <= 32_768 - 1024 - 1024)
        assertTrue(sent.messages.first().content.contains("authorized security workbench agent"))
    }
}

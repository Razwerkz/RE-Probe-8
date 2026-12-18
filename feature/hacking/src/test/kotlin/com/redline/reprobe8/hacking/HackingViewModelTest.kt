package com.redline.reprobe8.hacking

import com.redline.reprobe8.agent.engagement.EngagementStatus
import com.redline.reprobe8.agent.skills.SkillCatalog
import com.redline.reprobe8.agent.tools.ProbeToolSpec
import com.redline.reprobe8.agent.tools.ToolAvailability
import com.redline.reprobe8.agent.tools.ToolRisk
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmFunctionCall
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.LlmToolCall
import com.redline.reprobe8.llm.ServerStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HackingViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class ScriptedClient(
        private val script: ArrayDeque<List<ChatStreamEvent>>,
    ) : LlmClientApi {
        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = emptyFlow()
        override suspend fun checkHealth(): ServerStatus = ServerStatus.ONLINE
        override suspend fun fetchModels(): List<LlmModel> = emptyList()
        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = flow {
            val events = script.removeFirstOrNull() ?: emptyList()
            events.forEach { emit(it) }
        }
    }

    private class HangingClient : LlmClientApi {
        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = emptyFlow()
        override suspend fun checkHealth(): ServerStatus = ServerStatus.ONLINE
        override suspend fun fetchModels(): List<LlmModel> = emptyList()
        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = flow {
            awaitCancellation()
        }
    }

    private fun finalText(content: String): List<ChatStreamEvent> = listOf(
        ChatStreamEvent.ContentDelta(content),
        ChatStreamEvent.Completed(
            finishReason = "stop",
            contentChars = content.length,
            reasoningChars = 0,
            truncated = false,
        ),
    )

    private fun toolCall(id: String, callId: String = "call_1"): List<ChatStreamEvent> = listOf(
        ChatStreamEvent.Completed(
            finishReason = "tool_calls",
            contentChars = 0,
            reasoningChars = 0,
            truncated = false,
            toolCalls = listOf(
                LlmToolCall(id = callId, function = LlmFunctionCall(name = id, arguments = "{}")),
            ),
        ),
    )

    private fun snapshotTool(executed: MutableList<Map<String, String>>): AgentTool = AgentTool(
        spec = ProbeToolSpec(
            id = "selfdiag.snapshot",
            title = "Host readiness snapshot",
            description = "test",
            risk = ToolRisk.READ_ONLY,
            availability = ToolAvailability.AVAILABLE,
            requiredPermissions = emptyList(),
            inputHint = "none",
        ),
        schema = AgentToolbox.objectSchema(emptyMap()),
        execute = { args ->
            executed += args
            "snapshot-ok"
        },
    )

    @Test
    fun `skill catalog loads asynchronously and engagement state persists in the view model`() =
        runTest(testDispatcher) {
            val workspace = EngagementWorkspace()
            val executed = mutableListOf<Map<String, String>>()
            val toolbox = AgentToolbox(listOf(snapshotTool(executed)), workspace)
            val client = ScriptedClient(
                ArrayDeque(
                    listOf(
                        toolCall("selfdiag.snapshot"),
                        finalText("final summary"),
                    ),
                ),
            )
            val agent = HackingAgent(client, toolbox)
            var loaderCalls = 0
            val catalog = SkillCatalog(emptyList())
            val viewModel = HackingViewModel(
                workspace = workspace,
                toolbox = toolbox,
                agent = agent,
                skillLoader = {
                    loaderCalls += 1
                    catalog
                },
                ioDispatcher = testDispatcher,
            )

            assertEquals(0, loaderCalls)
            assertNull(viewModel.uiState.value.skillCatalog)
            runCurrent()
            advanceUntilIdle()
            assertEquals(1, loaderCalls)
            assertEquals(catalog, viewModel.uiState.value.skillCatalog)

            assertTrue(viewModel.createEngagement("127.0.0.1", "AUTH-1"))
            val created = viewModel.uiState.value
            assertNotNull(created.session)
            assertEquals(EngagementStatus.AWAITING_APPROVAL, created.sessionStatus)

            assertTrue(viewModel.approveEngagement())
            assertEquals(EngagementStatus.APPROVED, viewModel.uiState.value.sessionStatus)
            assertTrue(viewModel.runAgent("check readiness"))
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse(state.agentRunning)
            assertNull(state.agentError)
            assertEquals("final summary", state.agentResult)
            assertTrue(state.agentLogs.any { it.contains("GOAL") })
            assertEquals(1, state.workspaceSnapshot.facts.size)
            assertEquals(1, state.workspaceSnapshot.evidence.size)
            assertEquals(1, executed.size)

            viewModel.newEngagement()
            val reset = viewModel.uiState.value
            assertNull(reset.session)
            assertTrue(reset.agentLogs.isEmpty())
            assertNull(reset.agentResult)
            assertTrue(reset.workspaceSnapshot.goals.isEmpty())
        }

    @Test
    fun `cancelled agent run does not clobber newer run state`() = runTest(testDispatcher) {
        val workspace = EngagementWorkspace()
        val toolbox = AgentToolbox(listOf(snapshotTool(mutableListOf())), workspace)
        val client = HangingClient()
        val viewModel = HackingViewModel(
            workspace = workspace,
            toolbox = toolbox,
            agent = HackingAgent(client, toolbox),
            skillLoader = { SkillCatalog(emptyList()) },
            ioDispatcher = testDispatcher,
        )
        runCurrent()

        assertTrue(viewModel.createEngagement("127.0.0.1", "AUTH-1"))
        assertTrue(viewModel.approveEngagement())
        assertTrue(viewModel.runAgent("first"))
        runCurrent()
        assertTrue(viewModel.uiState.value.agentRunning)

        viewModel.newEngagement()
        assertTrue(viewModel.createEngagement("127.0.0.1", "AUTH-2"))
        assertTrue(viewModel.approveEngagement())
        assertTrue(viewModel.runAgent("second"))
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue("newer run must remain active after old job cleanup", state.agentRunning)
        assertEquals("AUTH-2", state.session?.scope?.authorizationRef)
        assertTrue(state.agentLogs.any { it.contains("second") })

        viewModel.newEngagement()
        runCurrent()
    }
}

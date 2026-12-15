package com.redline.reprobe8.inference

import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.ContextTrimmer
import com.redline.reprobe8.llm.FALLBACK_MODELS
import com.redline.reprobe8.llm.GEMINI_NANO_MODEL_ID
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LOCAL_LLM_PROVIDER_INFO
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.ModelLoadStatus
import com.redline.reprobe8.llm.ServerStatus
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InferenceViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `defaults to 1024 max tokens and fallback models then refreshes from client`() =
        runTest(testDispatcher) {
            val remoteModels = listOf(
                LlmModel("Qwen3.5-2B-IQ4_NL", status = ModelLoadStatus.LOADED),
                LlmModel("Qwen3.5-4B-IQ4_NL", status = ModelLoadStatus.SLEEPING),
                LlmModel("gemma-4-E2B-it-Q4_K_M", status = ModelLoadStatus.UNLOADED),
                LlmModel("gemma-4-E4B-it-Q4_0", status = ModelLoadStatus.LOADED),
            )
            val client = FakeLlmClient().apply { modelsResult = remoteModels }

            val viewModel = InferenceViewModel(client)
            assertEquals(FALLBACK_MODELS.map { it.id }, viewModel.uiState.value.models.map { it.id })
            assertEquals(1024, viewModel.uiState.value.maxTokens)

            advanceUntilIdle()
            val state = viewModel.uiState.value
            assertEquals(remoteModels, state.models)
            assertEquals(
                listOf("Qwen3.5-2B-IQ4_NL", "Qwen3.5-4B-IQ4_NL", "gemma-4-E2B-it-Q4_K_M", "gemma-4-E4B-it-Q4_0"),
                state.models.map { it.id },
            )
            assertEquals(
                listOf(ModelLoadStatus.LOADED, ModelLoadStatus.SLEEPING, ModelLoadStatus.UNLOADED, ModelLoadStatus.LOADED),
                state.models.map { it.status },
            )
            assertEquals(listOf(16384, 16384, 16384, 8192), state.models.map { it.contextLimit })
            assertEquals(1, client.fetchModelsCalls)
            assertEquals("Qwen3.5-2B-IQ4_NL", state.selectedModelId)
        }

    @Test
    fun `max tokens selector exposes required options and warns below 512`() = runTest(testDispatcher) {
        val viewModel = InferenceViewModel(FakeLlmClient())
        advanceUntilIdle()

        assertEquals(listOf(64, 512, 1024, 2048), MAX_TOKEN_OPTIONS)
        assertEquals(1024, viewModel.uiState.value.maxTokens)
        assertFalse(viewModel.uiState.value.showTokenFloorWarning)

        viewModel.selectMaxTokens(64)
        assertEquals(64, viewModel.uiState.value.maxTokens)
        assertTrue(viewModel.uiState.value.showTokenFloorWarning)

        viewModel.selectMaxTokens(512)
        assertFalse(viewModel.uiState.value.showTokenFloorWarning)

        viewModel.selectMaxTokens(2048)
        assertEquals(2048, viewModel.uiState.value.maxTokens)
        assertFalse(viewModel.uiState.value.showTokenFloorWarning)
    }

    @Test
    fun `send streams reasoning then content and clears cold load on first token`() = runTest(testDispatcher) {
        val channel = Channel<ChatStreamEvent>(Channel.UNLIMITED)
        val client = FakeLlmClient().apply { streamFactory = { channel.receiveAsFlow() } }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()

        viewModel.updateInput("Hello")
        viewModel.sendMessage()
        runCurrent()

        var state = viewModel.uiState.value
        assertTrue(state.isStreaming)
        assertEquals("Qwen3.5-2B-IQ4_NL", state.loadingModelId)
        assertEquals(2, state.messages.size)
        assertEquals(ChatRole.USER, state.messages[0].role)
        assertEquals("Hello", state.messages[0].content)
        assertEquals(ChatRole.ASSISTANT, state.messages[1].role)

        val request = client.requests.single()
        assertEquals("Qwen3.5-2B-IQ4_NL", request.model)
        assertEquals(1024, request.maxTokens)
        assertEquals(listOf(ChatMessage.ROLE_SYSTEM, ChatMessage.ROLE_USER), request.messages.map { it.role })
        assertEquals(INFERENCE_SYSTEM_PROMPT, request.messages.first().content)
        assertEquals("Hello", request.messages.last().content)

        channel.send(ChatStreamEvent.ReasoningDelta("Step 1"))
        runCurrent()
        state = viewModel.uiState.value
        assertNull(state.loadingModelId)
        assertTrue(state.isStreaming)
        assertEquals("Step 1", state.messages.last().reasoning)
        assertEquals("", state.messages.last().content)

        channel.send(ChatStreamEvent.ReasoningDelta(" step 2"))
        channel.send(ChatStreamEvent.ContentDelta("Hi"))
        channel.send(ChatStreamEvent.ContentDelta(" there"))
        channel.send(
            ChatStreamEvent.Completed(
                finishReason = "stop",
                contentChars = 8,
                reasoningChars = 13,
                truncated = false,
                suggestedMaxTokens = null,
            ),
        )
        channel.close()
        advanceUntilIdle()

        state = viewModel.uiState.value
        assertFalse(state.isStreaming)
        assertNull(state.loadingModelId)
        assertEquals("Step 1 step 2", state.messages.last().reasoning)
        assertEquals("Hi there", state.messages.last().content)
        assertFalse(state.messages.last().truncated)
        assertNull(state.messages.last().error)
    }

    @Test
    fun `reasoning only completion flags truncation and retry resends at 1024`() = runTest(testDispatcher) {
        var call = 0
        val client = FakeLlmClient().apply {
            streamFactory = {
                call += 1
                if (call == 1) {
                    flowOf(
                        ChatStreamEvent.ReasoningDelta("thinking..."),
                        ChatStreamEvent.Completed(
                            finishReason = "length",
                            contentChars = 0,
                            reasoningChars = 11,
                            truncated = true,
                            suggestedMaxTokens = 1024,
                        ),
                    )
                } else {
                    flowOf(
                        ChatStreamEvent.ContentDelta("Final answer"),
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 12,
                            reasoningChars = 0,
                            truncated = false,
                        ),
                    )
                }
            }
        }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()
        viewModel.selectMaxTokens(64)
        viewModel.sendMessage("Solve")

        advanceUntilIdle()
        var state = viewModel.uiState.value
        assertTrue(state.showTokenFloorWarning)
        val truncated = state.messages.last()
        assertTrue(truncated.truncated)
        assertEquals("", truncated.content)
        assertEquals("thinking...", truncated.reasoning)
        assertEquals(1024, truncated.suggestedMaxTokens)
        assertEquals(64, client.requests.first().maxTokens)

        viewModel.retryTruncated()
        advanceUntilIdle()
        state = viewModel.uiState.value
        assertEquals(1024, state.maxTokens)
        assertFalse(state.showTokenFloorWarning)
        assertEquals(2, client.requests.size)
        val retryRequest = client.requests[1]
        assertEquals(1024, retryRequest.maxTokens)
        assertEquals(
            listOf(ChatMessage.ROLE_SYSTEM, ChatMessage.ROLE_USER),
            retryRequest.messages.map { it.role },
        )
        assertEquals("Solve", retryRequest.messages.last().content)
        assertEquals(2, state.messages.size)
        assertEquals("Final answer", state.messages.last().content)
        assertFalse(state.messages.last().truncated)
    }

    @Test
    fun `context usage indicator tracks estimate and selected model limit`() = runTest(testDispatcher) {
        val client = FakeLlmClient().apply {
            streamFactory = {
                flowOf(
                    ChatStreamEvent.ContentDelta("Hi there"),
                    ChatStreamEvent.Completed(
                        finishReason = "stop",
                        contentChars = 8,
                        reasoningChars = 0,
                        truncated = false,
                    ),
                )
            }
        }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()

        viewModel.sendMessage("Hello")
        advanceUntilIdle()
        var state = viewModel.uiState.value
        val expectedTokens = ContextTrimmer.estimateTokens(
            listOf(
                ChatMessage.system(INFERENCE_SYSTEM_PROMPT),
                ChatMessage.user("Hello"),
                ChatMessage.assistant("Hi there"),
            ),
        )
        assertEquals(expectedTokens, state.estimatedContextTokens)
        assertEquals("$expectedTokens / 16k", state.contextUsageLabel)

        viewModel.selectModel("gemma-4-E4B-it-Q4_0")
        state = viewModel.uiState.value
        assertEquals("gemma-4-E4B-it-Q4_0", state.selectedModelId)
        assertEquals("$expectedTokens / 8k", state.contextUsageLabel)
    }

    @Test
    fun `long history is trimmed to selected model budget before streaming`() = runTest(testDispatcher) {
        val client = FakeLlmClient().apply {
            streamFactory = {
                flowOf(
                    ChatStreamEvent.ContentDelta("ok"),
                    ChatStreamEvent.Completed(
                        finishReason = "stop",
                        contentChars = 2,
                        reasoningChars = 0,
                        truncated = false,
                    ),
                )
            }
        }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()
        viewModel.selectModel("gemma-4-E4B-it-Q4_0")
        for (i in 0 until 8) {
            viewModel.sendMessage("u$i:" + "a".repeat(4000))
            advanceUntilIdle()
        }

        val lastRequest = client.requests.last()
        val budget = ContextTrimmer.safeContextBudgetFor("gemma-4-E4B-it-Q4_0")
        assertEquals("gemma-4-E4B-it-Q4_0", lastRequest.model)
        assertTrue(ContextTrimmer.estimateTokens(lastRequest.messages) <= budget)
        assertEquals(ChatMessage.ROLE_SYSTEM, lastRequest.messages.first().role)
        assertEquals("u7:" + "a".repeat(4000), lastRequest.messages.last().content)
        assertTrue("expected oldest pairs to be trimmed", lastRequest.messages.size < 16)
    }

    @Test
    fun `incoming initial prompt is sent as user message`() = runTest(testDispatcher) {
        val client = FakeLlmClient().apply {
            streamFactory = {
                flowOf(
                    ChatStreamEvent.ContentDelta("analysis"),
                    ChatStreamEvent.Completed(
                        finishReason = "stop",
                        contentChars = 8,
                        reasoningChars = 0,
                        truncated = false,
                    ),
                )
            }
        }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()
        val snapshot = """{"mode":"SELF_DIAG","summary":"ok"}"""

        viewModel.consumeInitialPrompt(snapshot)
        advanceUntilIdle()

        val request = client.requests.single()
        assertEquals(snapshot, request.messages.last().content)
        assertEquals(ChatMessage.ROLE_USER, request.messages.last().role)
        assertEquals("", viewModel.uiState.value.input)
        assertEquals("analysis", viewModel.uiState.value.messages.last().content)

        viewModel.consumeInitialPrompt("   ")
        advanceUntilIdle()
        assertEquals(1, client.requests.size)
    }

    @Test
    fun `stream failure clears loading and records error on assistant message`() = runTest(testDispatcher) {
        val client = FakeLlmClient().apply {
            streamFactory = { flow { throw IOException("LLM stream failed: HTTP 500") } }
        }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()

        viewModel.sendMessage("hi")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isStreaming)
        assertNull(state.loadingModelId)
        val assistant = state.messages.last()
        assertEquals(ChatRole.ASSISTANT, assistant.role)
        assertTrue(assistant.error!!.contains("500"))
    }

    @Test
    fun `nano model shows 4k context label and trims to 4k budget`() = runTest(testDispatcher) {
        val client = FakeLlmClient().apply {
            modelsResult = listOf(
                LlmModel(
                    id = GEMINI_NANO_MODEL_ID,
                    contextLimit = 4096,
                    status = ModelLoadStatus.LOADED,
                    displayName = "Gemini Nano (AICore)",
                ),
            )
            streamFactory = {
                flowOf(
                    ChatStreamEvent.ContentDelta("ok"),
                    ChatStreamEvent.Completed(
                        finishReason = "stop",
                        contentChars = 2,
                        reasoningChars = 0,
                        truncated = false,
                    ),
                )
            }
        }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()
        var state = viewModel.uiState.value
        assertEquals(GEMINI_NANO_MODEL_ID, state.selectedModelId)
        assertEquals("Gemini Nano (AICore)", state.selectedModel.displayName)

        viewModel.sendMessage("Hello")
        advanceUntilIdle()
        state = viewModel.uiState.value
        assertTrue(state.contextUsageLabel.endsWith(" / 4k"))

        for (i in 0 until 8) {
            viewModel.sendMessage("u$i:" + "a".repeat(2000))
            advanceUntilIdle()
        }
        val lastRequest = client.requests.last()
        assertEquals(GEMINI_NANO_MODEL_ID, lastRequest.model)
        assertTrue(
            ContextTrimmer.estimateTokens(lastRequest.messages) <=
                ContextTrimmer.safeContextBudgetFor(GEMINI_NANO_MODEL_ID),
        )
    }

    @Test
    fun `nano runtime token limit drives inference trimming budget`() = runTest(testDispatcher) {
        val client = FakeLlmClient().apply {
            modelsResult = listOf(
                LlmModel(
                    id = GEMINI_NANO_MODEL_ID,
                    contextLimit = 32_768,
                    status = ModelLoadStatus.LOADED,
                    displayName = "Gemini Nano (AICore)",
                ),
            )
            streamFactory = {
                flowOf(
                    ChatStreamEvent.ContentDelta("ok"),
                    ChatStreamEvent.Completed(
                        finishReason = "stop",
                        contentChars = 2,
                        reasoningChars = 0,
                        truncated = false,
                    ),
                )
            }
        }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()
        for (i in 0 until 8) {
            viewModel.sendMessage("u$i:" + "a".repeat(2000))
            advanceUntilIdle()
        }
        val lastRequest = client.requests.last()
        assertEquals(GEMINI_NANO_MODEL_ID, lastRequest.model)
        assertEquals(16, lastRequest.messages.size)
        assertTrue(
            ContextTrimmer.estimateTokens(lastRequest.messages) <=
                32_768 - ContextTrimmer.SAFETY_MARGIN_TOKENS,
        )
    }

    @Test
    fun `explicit nano failure never exposes llama fallback models`() = runTest(testDispatcher) {
        val client = FakeLlmClient().apply {
            providerInfo = LlmProviderInfo(
                id = "gemini-nano",
                label = "Gemini Nano (AICore)",
                activeModelId = GEMINI_NANO_MODEL_ID,
                contextLimitTokens = 4096,
                toolCallingSupported = true,
            )
            fetchError = IOException("aicore unavailable")
        }
        val viewModel = InferenceViewModel(client)

        val initial = viewModel.uiState.value
        assertEquals(listOf(GEMINI_NANO_MODEL_ID), initial.models.map { it.id })
        assertEquals(GEMINI_NANO_MODEL_ID, initial.selectedModelId)
        assertEquals("Gemini Nano (AICore)", initial.selectedModel.displayName)

        advanceUntilIdle()
        val after = viewModel.uiState.value
        assertEquals(listOf(GEMINI_NANO_MODEL_ID), after.models.map { it.id })
        assertEquals(1, client.fetchModelsCalls)
        assertFalse(after.isRefreshingModels)
    }

    @Test
    fun `stop generation cancels active stream keeps partial text and marks stopped`() =
        runTest(testDispatcher) {
            var cancelled = false
            val client = FakeLlmClient().apply {
                streamFactory = {
                    flow {
                        try {
                            emit(ChatStreamEvent.ContentDelta("partial answer"))
                            awaitCancellation()
                        } finally {
                            cancelled = true
                        }
                    }
                }
            }
            val viewModel = InferenceViewModel(client)
            advanceUntilIdle()
            viewModel.sendMessage("Hello")
            runCurrent()

            var state = viewModel.uiState.value
            assertTrue(state.isStreaming)
            assertEquals("partial answer", state.messages.last().content)

            viewModel.stopGeneration()
            runCurrent()

            state = viewModel.uiState.value
            assertFalse(state.isStreaming)
            assertNull(state.loadingModelId)
            assertEquals(ChatRole.ASSISTANT, state.messages.last().role)
            assertEquals("partial answer", state.messages.last().content)
            assertTrue(state.messages.last().stopped)
            assertTrue(cancelled)
        }

    @Test
    fun `stop generation before first token marks placeholder stopped and allows another prompt`() =
        runTest(testDispatcher) {
            var cancelled = false
            val client = FakeLlmClient().apply {
                streamFactory = {
                    flow {
                        try {
                            awaitCancellation()
                        } finally {
                            cancelled = true
                        }
                    }
                }
            }
            val viewModel = InferenceViewModel(client)
            advanceUntilIdle()
            viewModel.sendMessage("First")
            runCurrent()
            assertTrue(viewModel.uiState.value.isStreaming)

            viewModel.stopGeneration()
            runCurrent()

            var state = viewModel.uiState.value
            assertFalse(state.isStreaming)
            assertTrue(state.messages.last().stopped)
            assertTrue(cancelled)

            client.streamFactory = {
                flowOf(
                    ChatStreamEvent.ContentDelta("second"),
                    ChatStreamEvent.Completed(
                        finishReason = "stop",
                        contentChars = 6,
                        reasoningChars = 0,
                        truncated = false,
                    ),
                )
            }
            viewModel.sendMessage("Second")
            advanceUntilIdle()
            state = viewModel.uiState.value
            assertFalse(state.isStreaming)
            assertEquals("second", state.messages.last().content)
            assertEquals(2, client.requests.size)
        }

    @Test
    fun `new session clears messages input and context and cancels active stream`() =
        runTest(testDispatcher) {
            var cancelled = false
            val client = FakeLlmClient().apply {
                streamFactory = {
                    flow {
                        try {
                            emit(ChatStreamEvent.ContentDelta("working"))
                            awaitCancellation()
                        } finally {
                            cancelled = true
                        }
                    }
                }
            }
            val viewModel = InferenceViewModel(client)
            advanceUntilIdle()
            viewModel.selectModel("gemma-4-E4B-it-Q4_0")
            viewModel.selectMaxTokens(2048)
            viewModel.sendMessage("Hello")
            runCurrent()
            viewModel.updateInput("draft")
            assertTrue(viewModel.uiState.value.isStreaming)

            viewModel.newSession()
            runCurrent()

            val state = viewModel.uiState.value
            assertTrue(cancelled)
            assertFalse(state.isStreaming)
            assertNull(state.loadingModelId)
            assertTrue(state.messages.isEmpty())
            assertEquals("", state.input)
            assertEquals("gemma-4-E4B-it-Q4_0", state.selectedModelId)
            assertEquals(2048, state.maxTokens)
            assertEquals(
                ContextTrimmer.estimateTokens(listOf(ChatMessage.system(INFERENCE_SYSTEM_PROMPT))),
                state.estimatedContextTokens,
            )
        }

    @Test
    fun `streaming refreshes model statuses so loaded badge updates without manual refresh`() =
        runTest(testDispatcher) {
            val unloaded = FALLBACK_MODELS.map { it.copy(status = ModelLoadStatus.UNLOADED) }
            val loaded = unloaded.map {
                if (it.id == "Qwen3.5-2B-IQ4_NL") it.copy(status = ModelLoadStatus.LOADED) else it
            }
            val client = FakeLlmClient().apply {
                modelsResult = unloaded
                streamFactory = {
                    modelsResult = loaded
                    flowOf(
                        ChatStreamEvent.ContentDelta("ok"),
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 2,
                            reasoningChars = 0,
                            truncated = false,
                        ),
                    )
                }
            }
            val viewModel = InferenceViewModel(client)
            advanceUntilIdle()
            assertEquals(ModelLoadStatus.UNLOADED, viewModel.uiState.value.selectedModel.status)

            viewModel.sendMessage("Hello")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(
                ModelLoadStatus.LOADED,
                state.models.first { it.id == "Qwen3.5-2B-IQ4_NL" }.status,
            )
            assertEquals(ModelLoadStatus.LOADED, state.selectedModel.status)
            assertTrue(client.fetchModelsCalls >= 2)
        }

    private class FakeLlmClient : LlmClientApi {
        override var providerInfo: LlmProviderInfo = LOCAL_LLM_PROVIDER_INFO
        var modelsResult: List<LlmModel> = FALLBACK_MODELS
        var fetchModelsCalls: Int = 0
        var fetchError: Exception? = null
        val requests = mutableListOf<ChatRequest>()
        var streamFactory: (ChatRequest) -> Flow<ChatStreamEvent> = { flowOf() }

        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = emptyFlow()
        override suspend fun checkHealth(): ServerStatus = ServerStatus.ONLINE
        override suspend fun fetchModels(): List<LlmModel> {
            fetchModelsCalls += 1
            fetchError?.let { throw it }
            return modelsResult
        }

        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> {
            requests += request
            return streamFactory(request)
        }

        override fun close() = Unit
    }
}

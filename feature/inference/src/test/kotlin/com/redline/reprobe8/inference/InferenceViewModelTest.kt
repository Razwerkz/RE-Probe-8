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
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.ModelLoadStatus
import com.redline.reprobe8.llm.ServerStatus
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertNotNull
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

    @Test
    fun `prompt template populates composer without auto sending and remains editable`() =
        runTest(testDispatcher) {
            val client = FakeLlmClient()
            val viewModel = InferenceViewModel(client)
            advanceUntilIdle()
            val template = QUICK_PROMPT_TEMPLATES.first()

            viewModel.applyPromptTemplate(template)

            assertEquals(template.body, viewModel.uiState.value.input)
            assertTrue(client.requests.isEmpty())
            viewModel.updateInput(template.body + "custom detail")
            assertEquals(template.body + "custom detail", viewModel.uiState.value.input)
            assertTrue(client.requests.isEmpty())
        }

    @Test
    fun `regenerate assistant replaces response and reissues prior history`() = runTest(testDispatcher) {
        var call = 0
        val client = FakeLlmClient().apply {
            streamFactory = {
                call += 1
                flowOf(
                    ChatStreamEvent.ContentDelta(if (call == 1) "old answer" else "new answer"),
                    ChatStreamEvent.Completed(
                        finishReason = "stop",
                        contentChars = 10,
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
        val assistantId = viewModel.uiState.value.messages.last().id
        assertEquals("old answer", viewModel.uiState.value.messages.last().content)

        viewModel.regenerateAssistant(assistantId)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(2, state.messages.size)
        assertEquals("Hello", state.messages[0].content)
        assertEquals("new answer", state.messages[1].content)
        assertEquals(2, client.requests.size)
        assertEquals(listOf(ChatMessage.ROLE_SYSTEM, ChatMessage.ROLE_USER), client.requests[1].messages.map { it.role })
        assertEquals("Hello", client.requests[1].messages.last().content)
    }

    @Test
    fun `regenerate assistant is guarded while streaming`() = runTest(testDispatcher) {
        val channel = Channel<ChatStreamEvent>(Channel.UNLIMITED)
        val client = FakeLlmClient().apply { streamFactory = { channel.receiveAsFlow() } }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()
        viewModel.sendMessage("Hello")
        runCurrent()
        val assistantId = viewModel.uiState.value.messages.last().id

        viewModel.regenerateAssistant(assistantId)
        runCurrent()

        assertEquals(1, client.requests.size)
        assertEquals(2, viewModel.uiState.value.messages.size)
    }

    @Test
    fun `regenerateAssistant prunes metadata for removed messages but keeps surviving ids`() =
        runTest(testDispatcher) {
            var call = 0
            val client = FakeLlmClient().apply {
                streamFactory = {
                    call += 1
                    flowOf(
                        ChatStreamEvent.ContentDelta("answer$call"),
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
            viewModel.sendMessage("first")
            advanceUntilIdle()
            viewModel.sendMessage("second")
            advanceUntilIdle()
            val messages = viewModel.uiState.value.messages
            val firstUser = messages[0]
            val firstAssistant = messages[1]
            val secondUser = messages[2]
            val secondAssistant = messages[3]

            viewModel.togglePinned(firstUser.id)
            viewModel.toggleMessageReasoning(firstUser.id)
            viewModel.togglePinned(firstAssistant.id)
            viewModel.removeFromContext(secondUser.id)
            viewModel.toggleMessageReasoning(secondAssistant.id)

            viewModel.regenerateAssistant(firstAssistant.id)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(2, state.messages.size)
            assertEquals("answer3", state.messages[1].content)
            assertEquals(setOf(firstUser.id), state.pinnedMessageIds)
            assertTrue(state.excludedMessageIds.isEmpty())
            assertEquals(setOf(firstUser.id), state.reasoningExpandedById.keys)
        }

    @Test
    fun `retryTruncated prunes metadata for replaced truncated assistant`() =
        runTest(testDispatcher) {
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
            viewModel.sendMessage("Solve")
            advanceUntilIdle()
            val messages = viewModel.uiState.value.messages
            val user = messages[0]
            val truncatedAssistant = messages[1]
            viewModel.togglePinned(user.id)
            viewModel.removeFromContext(truncatedAssistant.id)
            viewModel.toggleMessageReasoning(truncatedAssistant.id)

            viewModel.retryTruncated()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(2, state.messages.size)
            assertEquals("Final answer", state.messages.last().content)
            assertEquals(setOf(user.id), state.pinnedMessageIds)
            assertTrue(state.excludedMessageIds.isEmpty())
            assertTrue(state.reasoningExpandedById.isEmpty())
        }

    @Test
    fun `editAndResend prunes stale metadata and re-includes edited user message`() =
        runTest(testDispatcher) {
            var call = 0
            val client = FakeLlmClient().apply {
                streamFactory = {
                    call += 1
                    flowOf(
                        ChatStreamEvent.ContentDelta("answer$call"),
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
            viewModel.sendMessage("first")
            advanceUntilIdle()
            viewModel.sendMessage("second")
            advanceUntilIdle()
            val messages = viewModel.uiState.value.messages
            val firstUser = messages[0]
            val firstAssistant = messages[1]
            val secondUser = messages[2]
            val secondAssistant = messages[3]

            viewModel.removeFromContext(firstUser.id)
            viewModel.removeFromContext(firstAssistant.id)
            viewModel.togglePinned(secondUser.id)
            viewModel.togglePinned(secondAssistant.id)
            viewModel.toggleMessageReasoning(secondAssistant.id)

            viewModel.editAndResend(firstUser.id, "edited first")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(2, state.messages.size)
            assertEquals("edited first", state.messages[0].content)
            assertTrue(state.pinnedMessageIds.isEmpty())
            assertTrue(state.excludedMessageIds.isEmpty())
            assertTrue(state.reasoningExpandedById.isEmpty())
            val request = client.requests.last()
            assertEquals(
                listOf("edited first"),
                request.messages.filter { it.role == ChatMessage.ROLE_USER }.map { it.content },
            )
            assertTrue(request.messages.none { it.content == "answer1" || it.content == "answer2" })
        }

    @Test
    fun `edit and resend updates user message drops later turns and resends`() = runTest(testDispatcher) {
        var call = 0
        val client = FakeLlmClient().apply {
            streamFactory = {
                call += 1
                flowOf(
                    ChatStreamEvent.ContentDelta("answer$call"),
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
        viewModel.sendMessage("first")
        advanceUntilIdle()
        viewModel.sendMessage("second")
        advanceUntilIdle()
        val firstUserId = viewModel.uiState.value.messages.first().id
        assertEquals(4, viewModel.uiState.value.messages.size)

        viewModel.editAndResend(firstUserId, "  edited first  ")
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(2, state.messages.size)
        assertEquals("edited first", state.messages[0].content)
        assertEquals(ChatRole.ASSISTANT, state.messages[1].role)
        assertEquals("answer3", state.messages[1].content)
        assertEquals(3, client.requests.size)
        assertEquals(
            listOf("edited first"),
            client.requests[2].messages.filter { it.role == ChatMessage.ROLE_USER }.map { it.content },
        )

        viewModel.editAndResend(firstUserId, "   ")
        advanceUntilIdle()
        assertEquals(3, client.requests.size)
    }

    @Test
    fun `delete message removes bubble and is guarded while streaming`() = runTest(testDispatcher) {
        val channel = Channel<ChatStreamEvent>(Channel.UNLIMITED)
        val client = FakeLlmClient().apply { streamFactory = { channel.receiveAsFlow() } }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()
        viewModel.sendMessage("Hello")
        runCurrent()
        val userId = viewModel.uiState.value.messages.first().id

        viewModel.deleteMessage(userId)
        runCurrent()
        assertEquals(2, viewModel.uiState.value.messages.size)

        channel.send(ChatStreamEvent.ContentDelta("done"))
        channel.send(
            ChatStreamEvent.Completed(
                finishReason = "stop",
                contentChars = 4,
                reasoningChars = 0,
                truncated = false,
            ),
        )
        channel.close()
        advanceUntilIdle()
        viewModel.deleteMessage(userId)
        assertEquals(1, viewModel.uiState.value.messages.size)
        assertEquals(ChatRole.ASSISTANT, viewModel.uiState.value.messages.single().role)
    }

    @Test
    fun `provider switch updates provider metadata and models without discarding messages`() =
        runTest(testDispatcher) {
            val providerFlow = MutableStateFlow<LlmProviderInfo>(LOCAL_LLM_PROVIDER_INFO)
            val client = FakeLlmClient().apply {
                this.providerFlow = providerFlow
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
            viewModel.sendMessage("Hello")
            advanceUntilIdle()
            assertEquals(2, viewModel.uiState.value.messages.size)

            val nano = LlmProviderInfo(
                id = "gemini-nano",
                label = "Gemini Nano (AICore)",
                activeModelId = GEMINI_NANO_MODEL_ID,
                contextLimitTokens = 4096,
                toolCallingSupported = true,
            )
            providerFlow.value = nano
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(nano, state.providerInfo)
            assertEquals(listOf(GEMINI_NANO_MODEL_ID), state.models.map { it.id })
            assertEquals(GEMINI_NANO_MODEL_ID, state.selectedModelId)
            assertEquals(2, state.messages.size)
            assertEquals("Hello", state.messages.first().content)
        }

    @Test
    fun `provider selected event records fallback provider and model metadata`() =
        runTest(testDispatcher) {
            val client = FakeLlmClient().apply {
                streamFactory = {
                    flowOf(
                        ChatStreamEvent.ProviderSelected(
                            providerId = "local-server",
                            providerLabel = "Local server (llama.cpp)",
                            modelId = "Qwen3.5-4B-IQ4_NL",
                            fallbackUsed = true,
                        ),
                        ChatStreamEvent.ContentDelta("fallback answer"),
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 15,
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

            val assistant = viewModel.uiState.value.messages.last()
            assertEquals("Local server (llama.cpp)", assistant.providerLabel)
            assertEquals("Qwen3.5-4B-IQ4_NL", assistant.actualModelId)
            assertTrue(assistant.fallbackUsed)
            assertFalse(viewModel.uiState.value.messages.first().fallbackUsed)
        }

    @Test
    fun `generation stats are recorded at completion and stop using injected clock`() =
        runTest(testDispatcher) {
            var now = 1_000L
            val channel = Channel<ChatStreamEvent>(Channel.UNLIMITED)
            val client = FakeLlmClient().apply { streamFactory = { channel.receiveAsFlow() } }
            val viewModel = InferenceViewModel(client, clock = { now })
            advanceUntilIdle()

            viewModel.sendMessage("Hello")
            runCurrent()
            now = 3_000L
            channel.send(ChatStreamEvent.ContentDelta("a".repeat(800)))
            channel.send(
                ChatStreamEvent.Completed(
                    finishReason = "stop",
                    contentChars = 800,
                    reasoningChars = 0,
                    truncated = false,
                ),
            )
            channel.close()
            advanceUntilIdle()

            val stats = viewModel.uiState.value.messages.last().stats
            assertTrue(stats != null)
            assertEquals(2_000L, stats!!.elapsedMs)
            assertEquals(200, stats.outputTokens)
            assertEquals(100.0, stats.tokensPerSecond, 0.001)

            now = 4_000L
            val channel2 = Channel<ChatStreamEvent>(Channel.UNLIMITED)
            client.streamFactory = { channel2.receiveAsFlow() }
            viewModel.sendMessage("Stop me")
            runCurrent()
            now = 4_000L
            channel2.send(ChatStreamEvent.ContentDelta("partial"))
            runCurrent()
            now = 4_500L
            viewModel.stopGeneration()
            runCurrent()

            val stoppedStats = viewModel.uiState.value.messages.last().stats
            assertTrue(stoppedStats != null)
            assertEquals(500L, stoppedStats!!.elapsedMs)
            assertTrue(viewModel.uiState.value.messages.last().stopped)
        }

    @Test
    fun `context budget warning triggers when input plus max tokens exceeds selected model`() =
        runTest(testDispatcher) {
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
            viewModel.sendMessage("a".repeat(26_000))
            advanceUntilIdle()

            viewModel.selectMaxTokens(1024)
            assertEquals(ContextBudgetSeverity.OK, viewModel.uiState.value.contextBudgetStatus.severity)

            viewModel.selectMaxTokens(2048)
            val exceeded = viewModel.uiState.value.contextBudgetStatus
            assertEquals(ContextBudgetSeverity.EXCEEDED, exceeded.severity)
            assertTrue(exceeded.message!!.contains("MAX_TOKENS"))
        }

    @Test
    fun `system prompt preset and custom instruction drive request system message`() =
        runTest(testDispatcher) {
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

            viewModel.setSystemPromptPreset("report")
            viewModel.sendMessage("Write it up")
            advanceUntilIdle()
            val reportPreset = SYSTEM_PROMPT_PRESETS.first { it.id == "report" }
            assertEquals(reportPreset.instruction, client.requests.single().messages.first().content)
            assertEquals(reportPreset.instruction, viewModel.uiState.value.effectiveSystemPrompt)

            viewModel.setCustomSystemPrompt("  Use custom instruction  ")
            viewModel.sendMessage("Next")
            advanceUntilIdle()
            assertEquals("Use custom instruction", client.requests[1].messages.first().content)
            assertEquals("Use custom instruction", viewModel.uiState.value.effectiveSystemPrompt)
        }

    @Test
    fun `per-message reasoning expansion overrides default and default applies to new messages`() =
        runTest(testDispatcher) {
            val client = FakeLlmClient().apply {
                streamFactory = {
                    flowOf(
                        ChatStreamEvent.ReasoningDelta("because"),
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 0,
                            reasoningChars = 7,
                            truncated = true,
                            suggestedMaxTokens = 1024,
                        ),
                    )
                }
            }
            val viewModel = InferenceViewModel(client)
            advanceUntilIdle()
            viewModel.sendMessage("First")
            advanceUntilIdle()
            val firstId = viewModel.uiState.value.messages.last().id
            assertTrue(viewModel.uiState.value.isReasoningExpanded(firstId))

            viewModel.toggleMessageReasoning(firstId)
            assertFalse(viewModel.uiState.value.isReasoningExpanded(firstId))

            viewModel.setShowReasoningByDefault(false)
            assertFalse(viewModel.uiState.value.isReasoningExpanded(firstId))

            viewModel.toggleMessageReasoning(firstId)
            assertTrue(viewModel.uiState.value.isReasoningExpanded(firstId))

            val secondId = viewModel.uiState.value.messages.first().id
            viewModel.setShowReasoningByDefault(false)
            assertFalse(viewModel.uiState.value.isReasoningExpanded(secondId))
        }

    @Test
    fun `attachment validation sets readable error and send includes attached text label`() =
        runTest(testDispatcher) {
            val client = FakeLlmClient().apply {
                streamFactory = {
                    flowOf(
                        ChatStreamEvent.ContentDelta("done"),
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 4,
                            reasoningChars = 0,
                            truncated = false,
                        ),
                    )
                }
            }
            val viewModel = InferenceViewModel(client)
            advanceUntilIdle()

            viewModel.attachTextFile("notes.txt", "hello attached".toByteArray())
            assertEquals("notes.txt", viewModel.uiState.value.pendingAttachment?.name)
            assertNull(viewModel.uiState.value.attachmentError)

            viewModel.sendMessage("Analyze")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            val user = state.messages.first()
            assertTrue(user.content.contains("Analyze"))
            assertTrue(user.content.contains("Attached: notes.txt"))
            assertTrue(user.content.contains("hello attached"))
            assertEquals("notes.txt", user.attachmentName)
            assertNull(state.pendingAttachment)
            assertEquals(user.content, client.requests.single().messages.last().content)

            viewModel.attachTextFile("blob.bin", byteArrayOf(0x00, 0x01, 0x02))
            assertNull(viewModel.uiState.value.pendingAttachment)
            assertTrue(viewModel.uiState.value.attachmentError!!.contains("binary"))
        }

    @Test
    fun `attachment only message can be sent without composer text`() = runTest(testDispatcher) {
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
        viewModel.attachTextFile("data.json", """{"a":1}""".toByteArray())

        viewModel.sendMessage("   ")
        advanceUntilIdle()

        val user = viewModel.uiState.value.messages.first()
        assertTrue(user.content.startsWith("Attached: data.json"))
        assertEquals(1, client.requests.size)
    }

    @Test
    fun `source handoff labels prompt metadata without changing text and new session clears it`() =
        runTest(testDispatcher) {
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

            viewModel.consumeInitialPrompt("RAW PROBE REPORT", "Network probe")
            advanceUntilIdle()

            var state = viewModel.uiState.value
            assertEquals("Network probe", state.currentSourceLabel)
            assertEquals("Network probe", state.messages.first().sourceLabel)
            assertEquals("RAW PROBE REPORT", client.requests.single().messages.last().content)
            val suggestions = sourceFollowUpSuggestions(state.currentSourceLabel)
            assertEquals(3, suggestions.size)
            viewModel.applyPromptTemplate(suggestions.first())
            assertEquals(suggestions.first().body, viewModel.uiState.value.input)
            assertEquals(1, client.requests.size)

            viewModel.newSession()
            assertNull(viewModel.uiState.value.currentSourceLabel)
            viewModel.sendMessage("manual")
            advanceUntilIdle()
            state = viewModel.uiState.value
            assertNull(state.messages.first().sourceLabel)
        }

    @Test
    fun `pinned context survives trimming and removed messages are omitted from requests`() =
        runTest(testDispatcher) {
            var call = 0
            val client = FakeLlmClient().apply {
                streamFactory = {
                    call += 1
                    flowOf(
                        ChatStreamEvent.ContentDelta("ok$call"),
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 3,
                            reasoningChars = 0,
                            truncated = false,
                        ),
                    )
                }
            }
            val viewModel = InferenceViewModel(client)
            advanceUntilIdle()
            viewModel.selectModel("gemma-4-E4B-it-Q4_0")
            viewModel.sendMessage("PINNED " + "p".repeat(3800))
            advanceUntilIdle()
            val pinnedUser = viewModel.uiState.value.messages.first { it.role == ChatRole.USER }
            viewModel.togglePinned(pinnedUser.id)
            assertTrue(pinnedUser.id in viewModel.uiState.value.pinnedMessageIds)

            for (i in 0 until 10) {
                viewModel.sendMessage("turn$i " + "a".repeat(3000))
                advanceUntilIdle()
            }
            val lastRequest = client.requests.last()
            assertTrue(lastRequest.messages.any { it.content.startsWith("PINNED ") })
            assertFalse(lastRequest.messages.any { it.content.startsWith("turn0 ") })

            val lastUser = viewModel.uiState.value.messages.last { it.role == ChatRole.USER }
            viewModel.removeFromContext(lastUser.id)
            assertTrue(lastUser.id in viewModel.uiState.value.excludedMessageIds)
            viewModel.sendMessage("after exclusion")
            advanceUntilIdle()
            val afterExclusion = client.requests.last()
            assertFalse(afterExclusion.messages.any { it.content == lastUser.content })

            viewModel.restoreToContext(lastUser.id)
            assertFalse(lastUser.id in viewModel.uiState.value.excludedMessageIds)

            viewModel.removeFromContext(lastUser.id)
            viewModel.togglePinned(lastUser.id)
            assertTrue(lastUser.id in viewModel.uiState.value.pinnedMessageIds)
            assertFalse(lastUser.id in viewModel.uiState.value.excludedMessageIds)
        }

    @Test
    fun `history auto saves restores session metadata and supports rename delete clear all`() =
        runTest(testDispatcher) {
            val file = java.io.File.createTempFile("reprobe8-vm-history", ".json").also { it.delete() }
            try {
                val store = InferenceHistoryStore(file)
                var now = 10_000L
                val client = FakeLlmClient().apply {
                    streamFactory = {
                        flowOf(
                            ChatStreamEvent.ContentDelta("answer"),
                            ChatStreamEvent.Completed(
                                finishReason = "stop",
                                contentChars = 6,
                                reasoningChars = 0,
                                truncated = false,
                            ),
                        )
                    }
                }
                val viewModel = InferenceViewModel(
                    client = client,
                    historyStore = store,
                    clock = { now },
                    ioDispatcher = testDispatcher,
                )
                advanceUntilIdle()
                viewModel.selectModel("gemma-4-E4B-it-Q4_0")
                viewModel.setSystemPromptPreset("report")
                viewModel.setCustomSystemPrompt("custom")
                viewModel.setShowReasoningByDefault(false)
                viewModel.sendMessage("Hello history")
                advanceUntilIdle()

                val firstState = viewModel.uiState.value
                val sessionId = firstState.currentSessionId
                assertTrue(sessionId != null)
                assertEquals(1, firstState.sessionHistory.size)
                assertTrue(firstState.currentSessionTitle.startsWith("Hello history"))

                now = 15_000L
                val assistantId = firstState.messages.last().id
                val userId = firstState.messages.first().id
                viewModel.toggleMessageReasoning(assistantId)
                viewModel.togglePinned(userId)
                advanceUntilIdle()

                viewModel.newSession()
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.messages.isEmpty())

                viewModel.loadSession(sessionId!!)
                advanceUntilIdle()
                val restored = viewModel.uiState.value
                assertEquals(2, restored.messages.size)
                assertEquals("Hello history", restored.messages.first().content)
                assertEquals("answer", restored.messages.last().content)
                assertEquals("gemma-4-E4B-it-Q4_0", restored.selectedModelId)
                assertEquals("report", restored.systemPromptPresetId)
                assertEquals("custom", restored.customSystemPrompt)
                assertFalse(restored.showReasoningByDefault)
                assertTrue(restored.isReasoningExpanded(assistantId))
                assertEquals(true, restored.reasoningExpandedById[assistantId])
                assertTrue(userId in restored.pinnedMessageIds)
                assertEquals(sessionId, restored.currentSessionId)

                val stored = store.load().sessions.single()
                assertEquals("Hello history", stored.messages.first().content)
                assertTrue(stored.createdAt > 0)
                assertTrue(stored.updatedAt >= stored.createdAt)

                viewModel.renameSession(sessionId, "  Renamed audit  ")
                advanceUntilIdle()
                assertEquals("Renamed audit", viewModel.uiState.value.sessionHistory.single().title)
                assertEquals("Renamed audit", store.load().sessions.single().title)

                viewModel.deleteSession(sessionId)
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.sessionHistory.isEmpty())
                assertTrue(store.load().sessions.isEmpty())
                assertNull(viewModel.uiState.value.currentSessionId)

                viewModel.sendMessage("Second session")
                advanceUntilIdle()
                viewModel.saveCurrentSession()
                advanceUntilIdle()
                assertTrue(store.load().sessions.isNotEmpty())

                viewModel.clearAllSessions()
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.sessionHistory.isEmpty())
                assertTrue(store.load().sessions.isEmpty())
            } finally {
                file.delete()
            }
        }

    @Test
    fun `loading a session with unavailable model falls back to current provider model`() =
        runTest(testDispatcher) {
            val file = java.io.File.createTempFile("reprobe8-vm-model", ".json").also { it.delete() }
            try {
                val store = InferenceHistoryStore(file)
                store.save(
                    listOf(
                        StoredInferenceSession(
                            id = "local-session",
                            title = "Local session",
                            createdAt = 1L,
                            updatedAt = 2L,
                            selectedModelId = "gemma-4-E4B-it-Q4_0",
                            providerId = "local-server",
                            providerLabel = "Local server (llama.cpp)",
                            messages = listOf(
                                StoredChatMessage(id = 1L, role = "USER", content = "Hello"),
                                StoredChatMessage(id = 2L, role = "ASSISTANT", content = "Hi"),
                            ),
                        ),
                    ),
                )
                val nanoInfo = LlmProviderInfo(
                    id = "gemini-nano",
                    label = "Gemini Nano (AICore)",
                    activeModelId = GEMINI_NANO_MODEL_ID,
                    contextLimitTokens = 4096,
                    toolCallingSupported = true,
                )
                val client = FakeLlmClient().apply {
                    providerInfo = nanoInfo
                    modelsResult = listOf(LlmModel(GEMINI_NANO_MODEL_ID, contextLimit = 4096, displayName = nanoInfo.label))
                }
                val viewModel = InferenceViewModel(
                    client = client,
                    historyStore = store,
                    ioDispatcher = testDispatcher,
                )
                advanceUntilIdle()

                viewModel.loadSession("local-session")
                advanceUntilIdle()

                val state = viewModel.uiState.value
                assertEquals(2, state.messages.size)
                assertEquals(GEMINI_NANO_MODEL_ID, state.selectedModelId)
                assertEquals(4096, state.selectedModel.contextLimit)
            } finally {
                file.delete()
            }
        }

    @Test
    fun `deleting last message removes the saved session from history`() = runTest(testDispatcher) {
        val file = java.io.File.createTempFile("reprobe8-vm-delete", ".json").also { it.delete() }
        try {
            val store = InferenceHistoryStore(file)
            val client = FakeLlmClient().apply {
                streamFactory = {
                    flowOf(
                        ChatStreamEvent.ContentDelta("answer"),
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 6,
                            reasoningChars = 0,
                            truncated = false,
                        ),
                    )
                }
            }
            val viewModel = InferenceViewModel(
                client = client,
                historyStore = store,
                ioDispatcher = testDispatcher,
            )
            advanceUntilIdle()
            viewModel.sendMessage("Hello")
            advanceUntilIdle()
            assertEquals(1, store.load().sessions.size)

            val ids = viewModel.uiState.value.messages.map { it.id }
            ids.forEach { viewModel.deleteMessage(it) }
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertTrue(state.messages.isEmpty())
            assertTrue(state.sessionHistory.isEmpty())
            assertNull(state.currentSessionId)
            assertTrue(store.load().sessions.isEmpty())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `editing custom system prompt and closing dialog persists it without sending`() =
        runTest(testDispatcher) {
            val file = java.io.File.createTempFile("reprobe8-vm-prompt", ".json").also { it.delete() }
            try {
                val store = InferenceHistoryStore(file)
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
                val viewModel = InferenceViewModel(
                    client = client,
                    historyStore = store,
                    ioDispatcher = testDispatcher,
                )
                advanceUntilIdle()
                viewModel.sendMessage("Hello")
                advanceUntilIdle()
                val requestsBefore = client.requests.size

                viewModel.setCustomSystemPrompt("Edited instruction")
                viewModel.saveCurrentSession()
                advanceUntilIdle()

                assertEquals(requestsBefore, client.requests.size)
                assertEquals("Edited instruction", store.load().sessions.single().customSystemPrompt)
                val sessionId = viewModel.uiState.value.currentSessionId!!
                viewModel.newSession()
                viewModel.loadSession(sessionId)
                advanceUntilIdle()
                assertEquals("Edited instruction", viewModel.uiState.value.customSystemPrompt)
            } finally {
                file.delete()
            }
        }

    @Test
    fun `manual follow-up after source handoff is not tagged and source context can be cleared`() =
        runTest(testDispatcher) {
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

            viewModel.consumeInitialPrompt("RAW REPORT", "Network probe")
            advanceUntilIdle()
            viewModel.sendMessage("manual follow-up")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            val userMessages = state.messages.filter { it.role == ChatRole.USER }
            assertEquals(2, userMessages.size)
            assertEquals("Network probe", userMessages[0].sourceLabel)
            assertNull(userMessages[1].sourceLabel)
            assertEquals("Network probe", state.currentSourceLabel)

            viewModel.clearSourceContext()
            assertNull(viewModel.uiState.value.currentSourceLabel)
        }

    @Test
    fun `corrupted saved history surfaces a notice without crashing`() = runTest(testDispatcher) {
        val file = java.io.File.createTempFile("reprobe8-vm-corrupt", ".json")
        try {
            file.writeText("{broken json")
            val viewModel = InferenceViewModel(
                client = FakeLlmClient(),
                historyStore = InferenceHistoryStore(file),
                ioDispatcher = testDispatcher,
            )
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.historyNotice != null)
            assertTrue(viewModel.uiState.value.sessionHistory.isEmpty())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `pending attachment contributes to context budget warning before send`() = runTest(testDispatcher) {
        val viewModel = InferenceViewModel(FakeLlmClient())
        advanceUntilIdle()
        viewModel.selectModel("gemma-4-E4B-it-Q4_0")
        assertEquals(ContextBudgetSeverity.OK, viewModel.uiState.value.contextBudgetStatus.severity)

        viewModel.attachTextFile("large.txt", "a".repeat(MAX_ATTACHMENT_BYTES).toByteArray())

        val state = viewModel.uiState.value
        assertTrue(state.messages.isEmpty())
        assertNotNull(state.pendingAttachment)
        val status = state.contextBudgetStatus
        assertEquals(ContextBudgetSeverity.EXCEEDED, status.severity)
        assertTrue(status.message.orEmpty().contains("CONTEXT BUDGET EXCEEDED"))
    }

    @Test
    fun `new session resets system prompt preset and custom prompt`() = runTest(testDispatcher) {
        val viewModel = InferenceViewModel(FakeLlmClient())
        advanceUntilIdle()
        viewModel.setSystemPromptPreset("report")
        viewModel.setCustomSystemPrompt("Custom prompt")
        assertEquals("report", viewModel.uiState.value.systemPromptPresetId)
        assertEquals("Custom prompt", viewModel.uiState.value.customSystemPrompt)

        viewModel.newSession()

        val state = viewModel.uiState.value
        assertEquals(DEFAULT_SYSTEM_PROMPT_PRESET_ID, state.systemPromptPresetId)
        assertEquals("", state.customSystemPrompt)
        assertEquals(INFERENCE_SYSTEM_PROMPT, state.effectiveSystemPrompt)
    }

    @Test
    fun `clearing composer clears pending source label`() = runTest(testDispatcher) {
        val channel = Channel<ChatStreamEvent>(Channel.UNLIMITED)
        val client = FakeLlmClient().apply { streamFactory = { channel.receiveAsFlow() } }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()
        viewModel.sendMessage("first")
        runCurrent()
        viewModel.consumeInitialPrompt("queued report", "Network probe")
        assertEquals("Network probe", viewModel.uiState.value.pendingSourceLabel)

        viewModel.updateInput("edited")
        assertEquals("Network probe", viewModel.uiState.value.pendingSourceLabel)
        viewModel.updateInput("")
        assertNull(viewModel.uiState.value.pendingSourceLabel)

        viewModel.stopGeneration()
        channel.close()
        advanceUntilIdle()
    }

    @Test
    fun `nano availability updates model load status`() = runTest(testDispatcher) {
        val nano = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 4096,
            toolCallingSupported = true,
            availability = LlmProviderAvailability.AVAILABLE,
        )
        val providerFlow = MutableStateFlow<LlmProviderInfo>(LOCAL_LLM_PROVIDER_INFO)
        val client = FakeLlmClient().apply { this.providerFlow = providerFlow }
        val viewModel = InferenceViewModel(client)
        advanceUntilIdle()

        providerFlow.value = nano.copy(availability = LlmProviderAvailability.UNAVAILABLE)
        advanceUntilIdle()
        var state = viewModel.uiState.value
        assertEquals(listOf(GEMINI_NANO_MODEL_ID), state.models.map { it.id })
        assertEquals(ModelLoadStatus.UNLOADED, state.selectedModel.status)

        providerFlow.value = nano
        advanceUntilIdle()
        state = viewModel.uiState.value
        assertEquals(ModelLoadStatus.LOADED, state.selectedModel.status)
    }

    @Test
    fun `context token estimate is computed once per state across derived getters`() {
        class CountingList<T>(private val delegate: List<T>) : AbstractList<T>() {
            var iteratorCalls = 0
            override val size: Int get() = delegate.size
            override fun get(index: Int): T = delegate[index]
            override fun iterator(): Iterator<T> {
                iteratorCalls += 1
                return delegate.iterator()
            }
        }
        val messages = CountingList(
            listOf(
                ChatUiMessage(id = 1, role = ChatRole.USER, content = "hello"),
                ChatUiMessage(id = 2, role = ChatRole.ASSISTANT, content = "world"),
            ),
        )
        val state = InferenceUiState(messages = messages)
        assertEquals(1, state.estimatedContextTokens.let { messages.iteratorCalls })
        assertEquals(1, state.contextUsageLabel.let { messages.iteratorCalls })
        assertEquals(1, state.contextUsageFraction.let { messages.iteratorCalls })
        assertEquals(1, state.contextBudgetStatus.let { messages.iteratorCalls })
    }

    @Test
    fun `history load is serialized with save and preserves sessions created while loading`() =
        runTest(testDispatcher) {
            val file = File.createTempFile("reprobe8-vm-history-race", ".json").also { it.delete() }
            try {
                val store = InferenceHistoryStore(file)
                store.save(
                    listOf(
                        StoredInferenceSession(
                            id = "old-session",
                            title = "Old session",
                            createdAt = 1L,
                            updatedAt = 2L,
                            messages = listOf(
                                StoredChatMessage(id = 1L, role = "USER", content = "Old question"),
                                StoredChatMessage(id = 2L, role = "ASSISTANT", content = "Old answer"),
                            ),
                        ),
                    ),
                )
                val io = PausableDispatcher()
                val client = FakeLlmClient().apply {
                    streamFactory = {
                        flowOf(
                            ChatStreamEvent.ContentDelta("new answer"),
                            ChatStreamEvent.Completed(
                                finishReason = "stop",
                                contentChars = 10,
                                reasoningChars = 0,
                                truncated = false,
                            ),
                        )
                    }
                }
                val viewModel = InferenceViewModel(
                    client = client,
                    historyStore = store,
                    clock = { 5_000L },
                    ioDispatcher = io,
                )
                runCurrent()

                viewModel.sendMessage("New question")
                advanceUntilIdle()
                val newSessionId = viewModel.uiState.value.currentSessionId
                assertTrue(newSessionId != null)

                repeat(4) {
                    io.runAll()
                    runCurrent()
                }
                advanceUntilIdle()

                val state = viewModel.uiState.value
                assertEquals(
                    setOf("old-session", newSessionId),
                    state.sessionHistory.map { it.id }.toSet(),
                )
                assertEquals(
                    setOf("old-session", newSessionId),
                    store.load().sessions.map { it.id }.toSet(),
                )
                assertEquals("Old answer", store.load().sessions.first { it.id == "old-session" }.messages.last().content)
            } finally {
                file.delete()
            }
        }

    @Test
    fun `clear all while history load is pending is not undone when load completes`() =
        runTest(testDispatcher) {
            val file = File.createTempFile("reprobe8-vm-clear-race", ".json").also { it.delete() }
            try {
                val store = InferenceHistoryStore(file)
                store.save(
                    listOf(
                        StoredInferenceSession(
                            id = "old-session",
                            title = "Old session",
                            createdAt = 1L,
                            updatedAt = 2L,
                            messages = listOf(StoredChatMessage(id = 1L, role = "USER", content = "Old")),
                        ),
                    ),
                )
                val io = PausableDispatcher()
                val viewModel = InferenceViewModel(
                    client = FakeLlmClient(),
                    historyStore = store,
                    ioDispatcher = io,
                )
                runCurrent()

                viewModel.clearAllSessions()
                repeat(4) {
                    io.runAll()
                    runCurrent()
                }
                advanceUntilIdle()

                val state = viewModel.uiState.value
                assertTrue(state.sessionHistory.isEmpty())
                assertTrue(store.load().sessions.isEmpty())
            } finally {
                file.delete()
            }
        }

    @Test
    fun `new session during streaming marks the persisted partial response stopped`() =
        runTest(testDispatcher) {
            val file = File.createTempFile("reprobe8-vm-stop-new", ".json").also { it.delete() }
            try {
                val store = InferenceHistoryStore(file)
                var now = 1_000L
                val client = FakeLlmClient().apply {
                    streamFactory = {
                        flow {
                            emit(ChatStreamEvent.ContentDelta("partial"))
                            awaitCancellation()
                        }
                    }
                }
                val viewModel = InferenceViewModel(
                    client = client,
                    historyStore = store,
                    clock = { now },
                    ioDispatcher = testDispatcher,
                )
                advanceUntilIdle()
                viewModel.sendMessage("Hello")
                runCurrent()
                assertEquals("partial", viewModel.uiState.value.messages.last().content)

                now = 2_000L
                viewModel.newSession()
                advanceUntilIdle()

                val stored = store.load().sessions.single()
                val assistant = stored.messages.last()
                assertEquals(ChatRole.ASSISTANT.name, assistant.role)
                assertEquals("partial", assistant.content)
                assertTrue(assistant.stopped)
                assertEquals(1_000L, assistant.statsElapsedMs)
                assertTrue(viewModel.uiState.value.messages.isEmpty())
            } finally {
                file.delete()
            }
        }

    @Test
    fun `deleting current session clears transcript so it is not resurrected by next send`() =
        runTest(testDispatcher) {
            val file = File.createTempFile("reprobe8-vm-delete-current", ".json").also { it.delete() }
            try {
                val store = InferenceHistoryStore(file)
                val client = FakeLlmClient().apply {
                    streamFactory = {
                        flowOf(
                            ChatStreamEvent.ContentDelta("answer"),
                            ChatStreamEvent.Completed(
                                finishReason = "stop",
                                contentChars = 6,
                                reasoningChars = 0,
                                truncated = false,
                            ),
                        )
                    }
                }
                val viewModel = InferenceViewModel(
                    client = client,
                    historyStore = store,
                    ioDispatcher = testDispatcher,
                )
                advanceUntilIdle()
                viewModel.sendMessage("First")
                advanceUntilIdle()
                val deletedId = viewModel.uiState.value.currentSessionId!!
                assertTrue(viewModel.uiState.value.messages.isNotEmpty())

                viewModel.deleteSession(deletedId)
                advanceUntilIdle()

                val cleared = viewModel.uiState.value
                assertTrue(cleared.messages.isEmpty())
                assertNull(cleared.currentSessionId)
                assertEquals("New session", cleared.currentSessionTitle)
                assertTrue(cleared.sessionHistory.isEmpty())
                assertTrue(store.load().sessions.isEmpty())

                viewModel.sendMessage("Second")
                advanceUntilIdle()
                val saved = store.load().sessions.single()
                assertTrue(saved.id != deletedId)
                assertEquals("Second", saved.messages.first().content)
                assertEquals(2, saved.messages.size)
            } finally {
                file.delete()
            }
        }

    @Test
    fun `clearing all sessions resets active transcript instead of leaving an unsaved draft`() =
        runTest(testDispatcher) {
            val file = File.createTempFile("reprobe8-vm-clear-all", ".json").also { it.delete() }
            try {
                val store = InferenceHistoryStore(file)
                val client = FakeLlmClient().apply {
                    streamFactory = {
                        flowOf(
                            ChatStreamEvent.ContentDelta("answer"),
                            ChatStreamEvent.Completed(
                                finishReason = "stop",
                                contentChars = 6,
                                reasoningChars = 0,
                                truncated = false,
                            ),
                        )
                    }
                }
                val viewModel = InferenceViewModel(
                    client = client,
                    historyStore = store,
                    ioDispatcher = testDispatcher,
                )
                advanceUntilIdle()
                viewModel.sendMessage("First")
                advanceUntilIdle()

                viewModel.clearAllSessions()
                advanceUntilIdle()

                val state = viewModel.uiState.value
                assertTrue(state.messages.isEmpty())
                assertNull(state.currentSessionId)
                assertEquals("New session", state.currentSessionTitle)
                assertTrue(state.sessionHistory.isEmpty())
                assertTrue(store.load().sessions.isEmpty())
            } finally {
                file.delete()
            }
        }

    @Test
    fun `refresh models discards a stale provider result after switching to nano`() =
        runTest(testDispatcher) {
            val providerFlow = MutableStateFlow<LlmProviderInfo>(LOCAL_LLM_PROVIDER_INFO)
            val gate = CompletableDeferred<Unit>()
            val client = FakeLlmClient().apply {
                this.providerFlow = providerFlow
                fetchGate = gate
                modelsResult = listOf(LlmModel("stale-local-model"))
            }
            val viewModel = InferenceViewModel(client)
            runCurrent()
            assertTrue(viewModel.uiState.value.isRefreshingModels)

            val nano = LlmProviderInfo(
                id = "gemini-nano",
                label = "Gemini Nano (AICore)",
                activeModelId = GEMINI_NANO_MODEL_ID,
                contextLimitTokens = 4096,
                toolCallingSupported = true,
            )
            providerFlow.value = nano
            runCurrent()
            assertFalse(viewModel.uiState.value.isRefreshingModels)
            assertEquals(listOf(GEMINI_NANO_MODEL_ID), viewModel.uiState.value.models.map { it.id })

            gate.complete(Unit)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(nano, state.providerInfo)
            assertEquals(listOf(GEMINI_NANO_MODEL_ID), state.models.map { it.id })
            assertFalse(state.isRefreshingModels)
        }

    @Test
    fun `switching to local server automatically refreshes local models`() =
        runTest(testDispatcher) {
            val nano = LlmProviderInfo(
                id = "gemini-nano",
                label = "Gemini Nano (AICore)",
                activeModelId = GEMINI_NANO_MODEL_ID,
                contextLimitTokens = 4096,
                toolCallingSupported = true,
            )
            val providerFlow = MutableStateFlow<LlmProviderInfo>(nano)
            val client = FakeLlmClient().apply {
                providerInfo = nano
                this.providerFlow = providerFlow
                modelsResult = listOf(
                    LlmModel(GEMINI_NANO_MODEL_ID, contextLimit = 4096, displayName = nano.label),
                )
            }
            val viewModel = InferenceViewModel(client)
            advanceUntilIdle()
            assertEquals(1, client.fetchModelsCalls)

            val localModels = listOf(LlmModel("fresh-local-model", status = ModelLoadStatus.LOADED))
            client.modelsResult = localModels
            providerFlow.value = LOCAL_LLM_PROVIDER_INFO
            advanceUntilIdle()

            assertEquals(2, client.fetchModelsCalls)
            val state = viewModel.uiState.value
            assertEquals(listOf("fresh-local-model"), state.models.map { it.id })
            assertEquals("fresh-local-model", state.selectedModelId)
        }

    @Test
    fun `history save failure surfaces a notice in ui state`() = runTest(testDispatcher) {
        val historyDir = File.createTempFile("reprobe8-vm-history-dir", "").also {
            it.delete()
            it.mkdirs()
        }
        try {
            val store = InferenceHistoryStore(historyDir)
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
            val viewModel = InferenceViewModel(
                client = client,
                historyStore = store,
                ioDispatcher = testDispatcher,
            )
            advanceUntilIdle()
            viewModel.dismissHistoryNotice()
            assertNull(viewModel.uiState.value.historyNotice)

            viewModel.sendMessage("Hello")
            advanceUntilIdle()

            val notice = viewModel.uiState.value.historyNotice
            assertTrue(notice != null)
            assertTrue(notice!!.contains("save", ignoreCase = true))
        } finally {
            historyDir.deleteRecursively()
        }
    }

    private class PausableDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun runAll() {
            while (true) {
                val task = tasks.removeFirstOrNull() ?: break
                task.run()
            }
        }
    }

    private class FakeLlmClient : LlmClientApi {
        override var providerInfo: LlmProviderInfo = LOCAL_LLM_PROVIDER_INFO
        var providerFlow: Flow<LlmProviderInfo>? = null
        var modelsResult: List<LlmModel> = FALLBACK_MODELS
        var fetchModelsCalls: Int = 0
        var fetchError: Exception? = null
        var fetchGate: CompletableDeferred<Unit>? = null
        val requests = mutableListOf<ChatRequest>()
        var streamFactory: (ChatRequest) -> Flow<ChatStreamEvent> = { flowOf() }

        override fun providerInfoFlow(): Flow<LlmProviderInfo> = providerFlow ?: super.providerInfoFlow()
        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = emptyFlow()
        override suspend fun checkHealth(): ServerStatus = ServerStatus.ONLINE
        override suspend fun fetchModels(): List<LlmModel> {
            fetchModelsCalls += 1
            fetchGate?.await()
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

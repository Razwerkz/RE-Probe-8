package com.redline.reprobe8.llm

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmProvidersTest {

    private class FakeClient(
        override val providerInfo: LlmProviderInfo = LOCAL_LLM_PROVIDER_INFO,
        private val streamFactory: (ChatRequest) -> Flow<ChatStreamEvent> = { emptyFlow() },
        private val status: ServerStatus = ServerStatus.ONLINE,
        private val models: List<LlmModel> = emptyList(),
        private val providerFlow: Flow<LlmProviderInfo>? = null,
    ) : LlmClientApi {
        val requests = mutableListOf<ChatRequest>()
        override fun providerInfoFlow(): Flow<LlmProviderInfo> = providerFlow ?: super.providerInfoFlow()
        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = flow { emit(status) }
        override suspend fun checkHealth(): ServerStatus = status
        override suspend fun fetchModels(): List<LlmModel> = models
        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> {
            requests += request
            return streamFactory(request)
        }
    }

    @Test
    fun `parseStored handles known modes and falls back to auto`() {
        assertEquals(LlmProviderMode.AUTO, LlmProviderMode.parseStored("AUTO"))
        assertEquals(LlmProviderMode.GEMINI_NANO, LlmProviderMode.parseStored("GEMINI_NANO"))
        assertEquals(LlmProviderMode.LOCAL_SERVER, LlmProviderMode.parseStored("LOCAL_SERVER"))
        assertEquals(LlmProviderMode.AUTO, LlmProviderMode.parseStored(null))
        assertEquals(LlmProviderMode.AUTO, LlmProviderMode.parseStored(""))
        assertEquals(LlmProviderMode.AUTO, LlmProviderMode.parseStored("unknown"))
    }

    @Test
    fun `selectProviders resolves auto by availability and tool support`() {
        assertEquals(
            ProviderSelection(LlmProviderKind.LOCAL_SERVER, LlmProviderKind.LOCAL_SERVER),
            selectProviders(LlmProviderMode.AUTO, nanoAvailable = false, nanoToolCallingSupported = false),
        )
        assertEquals(
            ProviderSelection(LlmProviderKind.GEMINI_NANO, LlmProviderKind.LOCAL_SERVER),
            selectProviders(LlmProviderMode.AUTO, nanoAvailable = true, nanoToolCallingSupported = false),
        )
        assertEquals(
            ProviderSelection(LlmProviderKind.GEMINI_NANO, LlmProviderKind.GEMINI_NANO),
            selectProviders(LlmProviderMode.AUTO, nanoAvailable = true, nanoToolCallingSupported = true),
        )
        assertEquals(
            ProviderSelection(LlmProviderKind.GEMINI_NANO, LlmProviderKind.GEMINI_NANO),
            selectProviders(LlmProviderMode.GEMINI_NANO, nanoAvailable = false, nanoToolCallingSupported = false),
        )
        assertEquals(
            ProviderSelection(LlmProviderKind.LOCAL_SERVER, LlmProviderKind.LOCAL_SERVER),
            selectProviders(LlmProviderMode.LOCAL_SERVER, nanoAvailable = true, nanoToolCallingSupported = true),
        )
    }

    @Test
    fun `gemini nano has a 4k context bucket and existing labels are unchanged`() {
        assertEquals(4096, ContextTrimmer.CONTEXT_4K)
        assertEquals(4096, ContextTrimmer.contextLimitFor(GEMINI_NANO_MODEL_ID))
        assertEquals("4k", LlmModel(id = GEMINI_NANO_MODEL_ID, contextLimit = 4096).contextLabel)
        assertEquals("8k", LlmModel(id = "gemma-4-E4B-it-Q4_0").contextLabel)
        assertEquals("16k", LlmModel(id = "Qwen3.5-4B-IQ4_NL").contextLabel)
        assertEquals("4k", LlmModel(id = "gemini-nano", displayName = "Gemini Nano (AICore)").contextLabel)
        assertEquals("32k", LlmModel(id = GEMINI_NANO_MODEL_ID, contextLimit = 32768).contextLabel)
    }

    @Test
    fun `auto fallback retries on fallback client when primary fails before emitting`() = runTest {
        val nanoInfo = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 4096,
            toolCallingSupported = true,
        )
        val primary = FakeClient(
            providerInfo = nanoInfo,
            status = ServerStatus.ONLINE,
            models = listOf(LlmModel(id = GEMINI_NANO_MODEL_ID, contextLimit = 4096)),
            streamFactory = { flow { throw IOException("busy") } },
        )
        val fallback = FakeClient(
            streamFactory = {
                flow {
                    emit(ChatStreamEvent.ContentDelta("fallback"))
                    emit(
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 8,
                            reasoningChars = 0,
                            truncated = false,
                        ),
                    )
                }
            },
            models = listOf(LlmModel(id = "fallback-model")),
            status = ServerStatus.OFFLINE,
        )
        val client = AutoFallbackLlmClient(primary, fallback)
        val request = ChatRequest(model = GEMINI_NANO_MODEL_ID, messages = listOf(ChatMessage.user("hi")))

        val events = client.streamChat(request).toList()

        assertEquals(3, events.size)
        assertEquals(
            ChatStreamEvent.ProviderSelected(
                providerId = LOCAL_LLM_PROVIDER_INFO.id,
                providerLabel = LOCAL_LLM_PROVIDER_INFO.label,
                modelId = LOCAL_TOOL_MODEL_ID,
                fallbackUsed = true,
            ),
            events.first(),
        )
        assertEquals(ChatStreamEvent.ContentDelta("fallback"), events[1])
        assertEquals(LOCAL_TOOL_MODEL_ID, fallback.requests.single().model)
        assertEquals(GEMINI_NANO_MODEL_ID, primary.requests.single().model)
        assertEquals(nanoInfo, client.providerInfo)
        assertEquals(ServerStatus.ONLINE, client.checkHealth())
        assertEquals(listOf(GEMINI_NANO_MODEL_ID), client.fetchModels().map { it.id })
    }

    @Test
    fun `auto fallback re-trims messages to the fallback context budget`() = runTest {
        val primary = FakeClient(
            streamFactory = { flow { throw IOException("request too large") } },
        )
        val fallback = FakeClient(
            streamFactory = {
                flow {
                    emit(ChatStreamEvent.ContentDelta("ok"))
                    emit(
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 2,
                            reasoningChars = 0,
                            truncated = false,
                        ),
                    )
                }
            },
        )
        val messages = listOf(ChatMessage.system("sys")) + (0 until 8).flatMap { i ->
            listOf(
                ChatMessage.user("u$i:" + "a".repeat(4000)),
                ChatMessage.assistant("a$i:" + "b".repeat(4000)),
            )
        }
        val fallbackModelId = ContextTrimmer.GEMMA_4_E4B_MODEL_ID
        val request = ChatRequest(
            model = GEMINI_NANO_MODEL_ID,
            messages = messages,
            maxTokens = 256,
        )
        val client = AutoFallbackLlmClient(
            primary = primary,
            fallback = fallback,
            fallbackModelId = fallbackModelId,
        )

        val events = client.streamChat(request).toList()

        assertTrue(events.first() is ChatStreamEvent.ProviderSelected)
        val fallbackRequest = fallback.requests.single()
        assertEquals(fallbackModelId, fallbackRequest.model)
        assertEquals(256, fallbackRequest.maxTokens)
        assertTrue("fallback should receive fewer messages", fallbackRequest.messages.size < messages.size)
        assertTrue(
            "fallback estimate must fit its context budget",
            ContextTrimmer.estimateTokens(fallbackRequest.messages) <=
                ContextTrimmer.safeContextBudgetFor(fallbackModelId),
        )
        assertEquals("sys", fallbackRequest.messages.first().content)
        assertEquals(messages, primary.requests.single().messages)
    }

    @Test
    fun `auto fallback trims to the fallback budget after reserving request maxTokens`() = runTest {
        val primary = FakeClient(
            streamFactory = { flow { throw IOException("request too large") } },
        )
        val fallback = FakeClient(
            streamFactory = {
                flow {
                    emit(ChatStreamEvent.ContentDelta("ok"))
                    emit(
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 2,
                            reasoningChars = 0,
                            truncated = false,
                        ),
                    )
                }
            },
        )
        val messages = listOf(ChatMessage.system("sys")) + (0 until 7).flatMap { i ->
            listOf(
                ChatMessage.user("u$i:" + "a".repeat(4000)),
                ChatMessage.assistant("a$i:" + "b".repeat(4000)),
            )
        } + ChatMessage.user("newest:" + "c".repeat(1100))
        val fallbackModelId = LOCAL_TOOL_MODEL_ID
        val request = ChatRequest(
            model = GEMINI_NANO_MODEL_ID,
            messages = messages,
            maxTokens = 2048,
        )
        val client = AutoFallbackLlmClient(
            primary = primary,
            fallback = fallback,
            fallbackModelId = fallbackModelId,
        )

        client.streamChat(request).toList()

        val fallbackRequest = fallback.requests.single()
        assertEquals(2048, fallbackRequest.maxTokens)
        assertTrue(
            "fallback should trim below the maxTokens-reserved budget",
            fallbackRequest.messages.size < messages.size,
        )
        val budget = ContextTrimmer.contextLimitFor(fallbackModelId) - 2048
        assertTrue(
            "fallback estimate must leave room for maxTokens",
            ContextTrimmer.estimateTokens(fallbackRequest.messages) <= budget,
        )
    }

    @Test
    fun `auto fallback announces primary provider metadata before streamed output`() = runTest {
        val nanoInfo = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 4096,
            toolCallingSupported = true,
        )
        val primary = FakeClient(
            providerInfo = nanoInfo,
            streamFactory = {
                flow {
                    emit(ChatStreamEvent.ContentDelta("nano"))
                    emit(
                        ChatStreamEvent.Completed(
                            finishReason = "stop",
                            contentChars = 4,
                            reasoningChars = 0,
                            truncated = false,
                        ),
                    )
                }
            },
        )
        val fallback = FakeClient()
        val client = AutoFallbackLlmClient(primary, fallback)
        val events = client.streamChat(
            ChatRequest(model = GEMINI_NANO_MODEL_ID, messages = listOf(ChatMessage.user("hi"))),
        ).toList()

        assertEquals(3, events.size)
        assertEquals(
            ChatStreamEvent.ProviderSelected(
                providerId = nanoInfo.id,
                providerLabel = nanoInfo.label,
                modelId = GEMINI_NANO_MODEL_ID,
                fallbackUsed = false,
            ),
            events.first(),
        )
        assertEquals(ChatStreamEvent.ContentDelta("nano"), events[1])
        assertTrue(fallback.requests.isEmpty())
    }

    @Test
    fun `auto fallback combines primary and fallback errors when both fail`() = runTest {
        val primary = FakeClient(
            streamFactory = { flow { throw IOException("nano busy") } },
        )
        val fallback = FakeClient(
            streamFactory = { flow { throw IOException("server down") } },
        )
        val client = AutoFallbackLlmClient(primary, fallback)

        val error = runCatching {
            client.streamChat(
                ChatRequest(model = GEMINI_NANO_MODEL_ID, messages = listOf(ChatMessage.user("hi"))),
            ).toList()
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertTrue(error!!.message!!.contains("nano busy"))
        assertTrue(error.message!!.contains("server down"))
    }

    @Test
    fun `auto fallback does not mix output when primary fails after emitting`() = runTest {
        val primary = FakeClient(
            streamFactory = {
                flow {
                    emit(ChatStreamEvent.ContentDelta("partial"))
                    throw IOException("quota exceeded")
                }
            },
        )
        val fallback = FakeClient()
        val client = AutoFallbackLlmClient(primary, fallback)
        val events = mutableListOf<ChatStreamEvent>()

        val error = runCatching {
            client.streamChat(
                ChatRequest(model = GEMINI_NANO_MODEL_ID, messages = listOf(ChatMessage.user("hi"))),
            ).collect { events += it }
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertTrue(error!!.message!!.contains("quota exceeded"))
        assertEquals(
            listOf(
                ChatStreamEvent.ProviderSelected(
                    providerId = LOCAL_LLM_PROVIDER_INFO.id,
                    providerLabel = LOCAL_LLM_PROVIDER_INFO.label,
                    modelId = GEMINI_NANO_MODEL_ID,
                    fallbackUsed = false,
                ),
                ChatStreamEvent.ContentDelta("partial"),
            ),
            events,
        )
        assertTrue(fallback.requests.isEmpty())
    }

    @Test
    fun `auto fallback propagates cancellation without falling back`() = runTest {
        val primary = FakeClient(
            streamFactory = { flow { throw CancellationException("cancelled") } },
        )
        val fallback = FakeClient()
        val client = AutoFallbackLlmClient(primary, fallback)

        val error = runCatching {
            client.streamChat(
                ChatRequest(model = GEMINI_NANO_MODEL_ID, messages = listOf(ChatMessage.user("hi"))),
            ).toList()
        }.exceptionOrNull()

        assertTrue(error is CancellationException)
        assertTrue(fallback.requests.isEmpty())
    }

    @Test
    fun `toolRunBlockedReason distinguishes availability states from missing function calling`() {
        val nanoInfo = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 4096,
            toolCallingSupported = true,
        )
        assertEquals(null, nanoInfo.toolRunBlockedReason)

        val downloadable = nanoInfo.copy(availability = LlmProviderAvailability.DOWNLOADABLE).toolRunBlockedReason
        assertTrue(downloadable!!.contains("downloadable"))
        assertTrue(downloadable.contains("Settings"))
        val downloading = nanoInfo.copy(availability = LlmProviderAvailability.DOWNLOADING).toolRunBlockedReason
        assertTrue(downloading!!.contains("downloading"))
        assertTrue(downloading.contains("Settings"))
        val unavailable = nanoInfo.copy(availability = LlmProviderAvailability.UNAVAILABLE).toolRunBlockedReason
        assertTrue(unavailable!!.contains("unavailable"))
        assertTrue(unavailable.contains("Settings"))

        val noTools = nanoInfo.copy(toolCallingSupported = false).toolRunBlockedReason
        assertTrue(noTools!!.contains("tool calling"))
        assertTrue(noTools.contains("Settings"))
        assertFalse(noTools.contains("unavailable"))
    }

    @Test
    fun `auto fallback exposes primary provider info stream`() = runTest {
        val first = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 4096,
            toolCallingSupported = true,
        )
        val second = first.copy(availability = LlmProviderAvailability.DOWNLOADING)
        val primary = FakeClient(
            providerInfo = first,
            providerFlow = flow { emit(first); emit(second) },
        )
        val client = AutoFallbackLlmClient(primary, FakeClient())
        assertEquals(listOf(first, second), client.providerInfoFlow().toList())
    }
}

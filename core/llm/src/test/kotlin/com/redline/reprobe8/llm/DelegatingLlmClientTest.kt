package com.redline.reprobe8.llm

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DelegatingLlmClientTest {

    private class FakeClient(
        override val providerInfo: LlmProviderInfo,
        private val status: ServerStatus,
        private val models: List<LlmModel>,
        private val streamEvents: List<ChatStreamEvent>,
    ) : LlmClientApi {
        val requests = mutableListOf<ChatRequest>()
        var closed = false

        override fun providerInfoFlow(): Flow<LlmProviderInfo> = flowOf(providerInfo)
        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = flow { emit(status) }
        override suspend fun checkHealth(): ServerStatus = status
        override suspend fun fetchModels(): List<LlmModel> = models
        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> {
            requests += request
            return flowOf(*streamEvents.toTypedArray())
        }

        override fun close() {
            closed = true
        }
    }

    private val infoA = LlmProviderInfo(
        id = "gemini-nano",
        label = "Gemini Nano (AICore)",
        activeModelId = GEMINI_NANO_MODEL_ID,
        contextLimitTokens = 4096,
        toolCallingSupported = true,
    )
    private val infoB = LOCAL_LLM_PROVIDER_INFO

    @Test
    fun `delegates calls to the current client and follows updates`() = runTest {
        val first = FakeClient(infoA, ServerStatus.ONLINE, listOf(LlmModel("a-model")), listOf(ChatStreamEvent.ContentDelta("a")))
        val second = FakeClient(infoB, ServerStatus.OFFLINE, listOf(LlmModel("b-model")), listOf(ChatStreamEvent.ContentDelta("b")))
        val holder = DelegatingLlmClient(first)

        assertEquals(infoA, holder.providerInfo)
        assertEquals(ServerStatus.ONLINE, holder.checkHealth())
        assertEquals(listOf("a-model"), holder.fetchModels().map { it.id })
        val request = ChatRequest(model = "a-model", messages = listOf(ChatMessage.user("hi")))
        assertEquals(listOf(ChatStreamEvent.ContentDelta("a")), holder.streamChat(request).toList())
        assertEquals(1, first.requests.size)
        assertEquals(0, second.requests.size)

        holder.update(second)

        assertEquals(infoB, holder.providerInfo)
        assertEquals(ServerStatus.OFFLINE, holder.checkHealth())
        assertEquals(listOf("b-model"), holder.fetchModels().map { it.id })
        assertEquals(listOf(ChatStreamEvent.ContentDelta("b")), holder.streamChat(request).toList())
        assertEquals(1, first.requests.size)
        assertEquals(1, second.requests.size)

        holder.close()
        assertEquals(true, second.closed)
    }

    @Test
    fun `provider info flow switches to the updated delegate`() = runTest {
        val first = FakeClient(infoA, ServerStatus.ONLINE, emptyList(), emptyList())
        val second = FakeClient(infoB, ServerStatus.OFFLINE, emptyList(), emptyList())
        val holder = DelegatingLlmClient(first)
        val received = mutableListOf<LlmProviderInfo>()

        val job = launch { holder.providerInfoFlow().take(2).toList(received) }
        advanceUntilIdle()
        holder.update(second)
        advanceUntilIdle()
        job.join()

        assertEquals(listOf(infoA, infoB), received)
    }

    @Test
    fun `health flow switches to the updated delegate`() = runTest {
        val first = FakeClient(infoA, ServerStatus.ONLINE, emptyList(), emptyList())
        val second = FakeClient(infoB, ServerStatus.OFFLINE, emptyList(), emptyList())
        val holder = DelegatingLlmClient(first)
        val received = mutableListOf<ServerStatus>()

        val job = launch { holder.healthFlow().take(2).toList(received) }
        advanceUntilIdle()
        holder.update(second)
        advanceUntilIdle()
        job.join()

        assertEquals(listOf(ServerStatus.ONLINE, ServerStatus.OFFLINE), received)
    }

    @Test
    fun `in-flight stream stays on the captured delegate after update`() = runTest {
        val firstEvents = kotlinx.coroutines.flow.flow {
            emit(ChatStreamEvent.ContentDelta("first"))
            kotlinx.coroutines.delay(50)
            emit(ChatStreamEvent.ContentDelta("still-first"))
        }
        val first = object : LlmClientApi {
            override val providerInfo: LlmProviderInfo = infoA
            override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = emptyFlow()
            override suspend fun checkHealth(): ServerStatus = ServerStatus.ONLINE
            override suspend fun fetchModels(): List<LlmModel> = emptyList()
            override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = firstEvents
        }
        val second = FakeClient(infoB, ServerStatus.OFFLINE, emptyList(), listOf(ChatStreamEvent.ContentDelta("second")))
        val holder = DelegatingLlmClient(first)
        val request = ChatRequest(model = "a-model", messages = listOf(ChatMessage.user("hi")))

        val received = mutableListOf<ChatStreamEvent>()
        val job = launch {
            holder.streamChat(request).collect { received += it }
            holder.update(second)
            holder.streamChat(request).collect { received += it }
        }
        advanceUntilIdle()
        job.join()

        assertEquals(
            listOf(
                ChatStreamEvent.ContentDelta("first"),
                ChatStreamEvent.ContentDelta("still-first"),
                ChatStreamEvent.ContentDelta("second"),
            ),
            received,
        )
    }
}

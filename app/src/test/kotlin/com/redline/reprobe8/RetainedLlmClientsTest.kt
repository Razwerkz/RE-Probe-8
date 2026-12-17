package com.redline.reprobe8

import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.DelegatingLlmClient
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.ServerStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RetainedLlmClientsTest {

    private class FakeClient(
        override val providerInfo: LlmProviderInfo,
    ) : LlmClientApi {
        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = emptyFlow()
        override suspend fun checkHealth(): ServerStatus = ServerStatus.ONLINE
        override suspend fun fetchModels(): List<LlmModel> = emptyList()
        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = emptyFlow()
    }

    private fun info(id: String) = LlmProviderInfo(
        id = id,
        label = id,
        activeModelId = "$id-model",
        contextLimitTokens = 4096,
        toolCallingSupported = true,
    )

    @Test
    fun `holders stay stable across recreation and follow the latest delegate`() {
        val retained = RetainedLlmClients()
        val first = FakeClient(info("first"))
        val second = FakeClient(info("second"))
        val third = FakeClient(info("third"))

        val inferenceHolder: DelegatingLlmClient = retained.inferenceClient(first)
        assertSame(inferenceHolder, retained.inferenceClient(second))
        assertEquals("first", inferenceHolder.providerInfo.id)

        inferenceHolder.update(second)
        assertEquals("second", inferenceHolder.providerInfo.id)

        // A recreated composition asks for the holder again with a fresh client.
        assertSame(inferenceHolder, retained.inferenceClient(third))
        inferenceHolder.update(third)
        assertEquals("third", inferenceHolder.providerInfo.id)

        val hackingHolder = retained.hackingClient(first)
        assertSame(hackingHolder, retained.hackingClient(second))
        assertEquals("first", hackingHolder.providerInfo.id)
        hackingHolder.update(second)
        assertEquals("second", hackingHolder.providerInfo.id)
    }
}

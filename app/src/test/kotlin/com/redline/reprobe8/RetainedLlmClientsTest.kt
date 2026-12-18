package com.redline.reprobe8

import androidx.lifecycle.ViewModelStore
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.DelegatingLlmClient
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.nano.NanoBackend
import com.redline.reprobe8.nano.NanoCapabilities
import com.redline.reprobe8.nano.NanoDownloadEvent
import com.redline.reprobe8.nano.NanoFeatureStatus
import com.redline.reprobe8.nano.NanoGenerateRequest
import com.redline.reprobe8.nano.NanoModelConfig
import com.redline.reprobe8.nano.NanoModelManager
import com.redline.reprobe8.nano.NanoStreamEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RetainedLlmClientsTest {

    private class FakeClient(
        override val providerInfo: LlmProviderInfo,
    ) : LlmClientApi {
        var closed = false

        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = emptyFlow()
        override suspend fun checkHealth(): ServerStatus = ServerStatus.ONLINE
        override suspend fun fetchModels(): List<LlmModel> = emptyList()
        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = emptyFlow()
        override fun close() {
            closed = true
        }
    }

    private class FakeNanoBackend : NanoBackend {
        var closed = false

        override suspend fun probe(config: NanoModelConfig): NanoCapabilities =
            NanoCapabilities(status = NanoFeatureStatus.AVAILABLE, config = config)

        override fun download(config: NanoModelConfig): Flow<NanoDownloadEvent> = emptyFlow()
        override suspend fun countTokens(config: NanoModelConfig, request: NanoGenerateRequest): Int = 0
        override fun generate(config: NanoModelConfig, request: NanoGenerateRequest): Flow<NanoStreamEvent> =
            emptyFlow()

        override fun close() {
            closed = true
        }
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

    @Test
    fun `local client is reused for the same base url and rebuilt when it changes`() {
        val created = mutableListOf<FakeClient>()
        val retained = RetainedLlmClients(
            localClientFactory = { url ->
                FakeClient(info(url)).also { created += it }
            },
        )

        val first = retained.localClient("http://127.0.0.1:8080/v1")
        assertSame(first, retained.localClient("http://127.0.0.1:8080/v1"))
        assertEquals(1, created.size)
        assertFalse(created[0].closed)

        val second = retained.localClient("http://127.0.0.1:9090/v1")
        assertNotSame(first, second)
        assertEquals(2, created.size)
        assertTrue(created[0].closed)
        assertFalse(created[1].closed)
    }

    @Test
    fun `nano stack is reused and everything closes when the view model is cleared`() {
        val backend = FakeNanoBackend()
        var nanoClient: FakeClient? = null
        val retained = RetainedLlmClients(
            localClientFactory = { url -> FakeClient(info(url)) },
            nanoBackendFactory = { backend },
            nanoManagerFactory = { NanoModelManager(it) },
            nanoClientFactory = { _, _ ->
                FakeClient(info("gemini-nano")).also { nanoClient = it }
            },
        )

        val manager = retained.nanoManager()
        assertSame(manager, retained.nanoManager())
        val client = retained.nanoClient()
        assertSame(client, retained.nanoClient())
        assertSame(client, nanoClient)
        val localClient = retained.localClient("http://127.0.0.1:8080/v1")
        assertFalse(backend.closed)
        assertFalse((localClient as FakeClient).closed)

        val store = ViewModelStore()
        store.put("retained-llm-clients", retained)
        store.clear()

        assertTrue(backend.closed)
        assertTrue(localClient.closed)
    }
}

package com.redline.reprobe8.nano

import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.ContextTrimmer
import com.redline.reprobe8.llm.DEFAULT_MAX_TOKENS
import com.redline.reprobe8.llm.GEMINI_NANO_MODEL_ID
import com.redline.reprobe8.llm.LlmFunctionCall
import com.redline.reprobe8.llm.LlmFunctionSpec
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.LlmToolCall
import com.redline.reprobe8.llm.LlmToolSpec
import com.redline.reprobe8.llm.ModelLoadStatus
import com.redline.reprobe8.llm.ServerStatus
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NanoLlmClientTest {

    private class FakeNanoBackend : NanoBackend {
        val capabilities = mutableMapOf<NanoModelConfig, NanoCapabilities>()
        var tokenCount = 0
        var countTokensCalls = 0
        val generateCalls = mutableListOf<Pair<NanoModelConfig, NanoGenerateRequest>>()
        var generateFlow: (NanoGenerateRequest) -> Flow<NanoStreamEvent> = { emptyFlow() }
        var downloadFlow: Flow<NanoDownloadEvent> = emptyFlow()

        override suspend fun probe(config: NanoModelConfig): NanoCapabilities =
            capabilities[config] ?: NanoCapabilities(NanoFeatureStatus.UNAVAILABLE, config)

        override fun download(config: NanoModelConfig): Flow<NanoDownloadEvent> = downloadFlow

        override suspend fun countTokens(config: NanoModelConfig, request: NanoGenerateRequest): Int {
            countTokensCalls++
            return tokenCount
        }

        override fun generate(
            config: NanoModelConfig,
            request: NanoGenerateRequest,
        ): Flow<NanoStreamEvent> {
            generateCalls += config to request
            return generateFlow(request)
        }
    }

    private val stable = NanoModelConfig.STABLE_DEFAULT

    private fun availableCaps(
        functionCalling: Boolean = false,
        thinking: Boolean = false,
        tokenLimit: Int = 4096,
    ) = NanoCapabilities(
        status = NanoFeatureStatus.AVAILABLE,
        config = stable,
        baseModelName = "nano-v4",
        tokenLimit = tokenLimit,
        functionCalling = functionCalling,
        thinking = thinking,
    )

    private fun userRequest(
        tools: List<LlmToolSpec> = emptyList(),
        maxTokens: Int = 256,
    ) = ChatRequest(
        model = GEMINI_NANO_MODEL_ID,
        messages = listOf(ChatMessage.user("hello")),
        maxTokens = maxTokens,
        tools = tools,
    )

    private fun toolSpec() = LlmToolSpec(
        function = LlmFunctionSpec(
            name = "selfdiag.snapshot",
            description = "Host readiness snapshot",
            parameters = buildJsonObject { put("type", "object") },
        ),
    )

    @Test
    fun `provider info reflects runtime capabilities`() {
        val backend = FakeNanoBackend()
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)

        assertEquals("gemini-nano", client.providerInfo.id)
        assertEquals("Gemini Nano (AICore)", client.providerInfo.label)
        assertEquals(GEMINI_NANO_MODEL_ID, client.providerInfo.activeModelId)
        assertEquals(4096, client.providerInfo.contextLimitTokens)
        assertFalse(client.providerInfo.toolCallingSupported)
        assertEquals(LlmProviderAvailability.UNAVAILABLE, client.providerInfo.availability)
    }

    @Test
    fun `provider info updates from manager capabilities`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps(functionCalling = true, tokenLimit = 6000)
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        assertEquals(6000, client.providerInfo.contextLimitTokens)
        assertTrue(client.providerInfo.toolCallingSupported)
        assertEquals(LlmProviderAvailability.AVAILABLE, client.providerInfo.availability)
    }

    @Test
    fun `fetchModels returns nano model and refreshes when capabilities missing`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps(tokenLimit = 5000)
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)

        val models = client.fetchModels()

        val model = models.single()
        assertEquals(GEMINI_NANO_MODEL_ID, model.id)
        assertEquals("Gemini Nano (AICore)", model.displayName)
        assertEquals(5000, model.contextLimit)
        assertEquals("8k", model.contextLabel)
        assertEquals(ModelLoadStatus.LOADED, model.status)
    }

    @Test
    fun `fetchModels marks unavailable nano as unloaded`() = runTest {
        val backend = FakeNanoBackend()
        val manager = NanoModelManager(backend)
        manager.refresh()
        val client = NanoLlmClient(backend, manager)

        val model = client.fetchModels().single()

        assertEquals(ModelLoadStatus.UNLOADED, model.status)
        assertEquals(ContextTrimmer.CONTEXT_4K, model.contextLimit)
    }

    @Test
    fun `healthFlow emits offline then online as manager state changes`() = runTest {
        val backend = FakeNanoBackend()
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        val statuses = mutableListOf<ServerStatus>()

        val job = launch { client.healthFlow().collect { statuses += it } }
        runCurrent()
        assertEquals(listOf(ServerStatus.OFFLINE), statuses)

        backend.capabilities[stable] = availableCaps()
        manager.refresh()
        runCurrent()
        assertEquals(listOf(ServerStatus.OFFLINE, ServerStatus.ONLINE), statuses)
        job.cancel()
    }

    @Test
    fun `checkHealth refreshes and maps availability`() = runTest {
        val backend = FakeNanoBackend()
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)

        assertEquals(ServerStatus.OFFLINE, client.checkHealth())

        backend.capabilities[stable] = availableCaps()
        assertEquals(ServerStatus.ONLINE, client.checkHealth())
    }

    @Test
    fun `streamChat maps thoughts text and completion`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps()
            generateFlow = {
                flow {
                    emit(NanoStreamEvent.ThoughtDelta("think"))
                    emit(NanoStreamEvent.TextDelta("hel"))
                    emit(NanoStreamEvent.TextDelta("lo"))
                }
            }
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        val events = client.streamChat(userRequest(maxTokens = 128)).toList()

        assertEquals(
            listOf(
                ChatStreamEvent.ReasoningDelta("think"),
                ChatStreamEvent.ContentDelta("hel"),
                ChatStreamEvent.ContentDelta("lo"),
                ChatStreamEvent.Completed(
                    finishReason = "stop",
                    contentChars = 5,
                    reasoningChars = 5,
                    truncated = false,
                    suggestedMaxTokens = null,
                    toolCalls = emptyList(),
                ),
            ),
            events,
        )
        val captured = backend.generateCalls.single().second
        assertEquals(128, captured.maxOutputTokens)
        assertFalse(captured.enableThinking)
    }

    @Test
    fun `reasoning-only response is reported as truncated with retry suggestion`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps()
            generateFlow = {
                flow { emit(NanoStreamEvent.ThoughtDelta("thinking only")) }
            }
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        val events = client.streamChat(userRequest(maxTokens = 64)).toList()

        val completed = events.filterIsInstance<ChatStreamEvent.Completed>().single()
        assertEquals(0, completed.contentChars)
        assertTrue(completed.reasoningChars > 0)
        assertTrue(completed.truncated)
        assertEquals(DEFAULT_MAX_TOKENS, completed.suggestedMaxTokens)
    }

    @Test
    fun `streamChat maps tool calls with ids and normalized arguments`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps(functionCalling = true, thinking = true)
            generateFlow = {
                flow {
                    emit(
                        NanoStreamEvent.ToolCalls(
                            listOf(
                                NanoFunctionCall(null, "selfdiag.snapshot", ""),
                                NanoFunctionCall(
                                    id = "call_b",
                                    name = "net.tcp_probe",
                                    argumentsJson = """{"host":"127.0.0.1","port":8080}""",
                                ),
                            ),
                        ),
                    )
                }
            }
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        val events = client.streamChat(userRequest(tools = listOf(toolSpec()))).toList()

        val deltas = events.filterIsInstance<ChatStreamEvent.ToolCallDelta>()
        assertEquals(listOf(0, 1), deltas.map { it.index })
        assertEquals("call_0", deltas[0].id)
        assertEquals("selfdiag.snapshot", deltas[0].name)
        assertEquals("{}", deltas[0].argumentsDelta)
        assertEquals("call_b", deltas[1].id)
        assertEquals("net.tcp_probe", deltas[1].name)

        val completed = events.filterIsInstance<ChatStreamEvent.Completed>().single()
        assertEquals("tool_calls", completed.finishReason)
        assertFalse(completed.truncated)
        assertEquals(
            listOf(
                LlmToolCall(
                    id = "call_0",
                    function = LlmFunctionCall(name = "selfdiag.snapshot", arguments = "{}"),
                ),
                LlmToolCall(
                    id = "call_b",
                    function = LlmFunctionCall(
                        name = "net.tcp_probe",
                        arguments = """{"host":"127.0.0.1","port":8080}""",
                    ),
                ),
            ),
            completed.toolCalls,
        )
        val captured = backend.generateCalls.single().second
        assertTrue(captured.enableThinking)
    }

    @Test
    fun `thinking is disabled when request has no tools or capabilities lack thinking`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps(functionCalling = true, thinking = true)
            generateFlow = { flow { emit(NanoStreamEvent.TextDelta("ok")) } }
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        client.streamChat(userRequest(tools = emptyList())).toList()
        assertFalse(backend.generateCalls.last().second.enableThinking)

        backend.capabilities[stable] = availableCaps(functionCalling = true, thinking = false)
        manager.refresh()
        client.streamChat(userRequest(tools = listOf(toolSpec()))).toList()
        assertFalse(backend.generateCalls.last().second.enableThinking)
    }

    @Test
    fun `tool request fails before backend call when function calling unsupported`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps(functionCalling = false)
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        val error = runCatching {
            client.streamChat(userRequest(tools = listOf(toolSpec()))).toList()
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertTrue(error!!.message!!.contains("function calling"))
        assertTrue(error.message!!.contains("Settings"))
        assertEquals(0, backend.countTokensCalls)
        assertTrue(backend.generateCalls.isEmpty())
    }

    @Test
    fun `unavailable nano fails before countTokens and generate`() = runTest {
        val backend = FakeNanoBackend()
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        val error = runCatching { client.streamChat(userRequest()).toList() }.exceptionOrNull()

        assertTrue(error is IOException)
        assertTrue(error!!.message!!.contains("UNAVAILABLE"))
        assertTrue(error.message!!.contains("Settings"))
        assertEquals(0, backend.countTokensCalls)
        assertTrue(backend.generateCalls.isEmpty())
    }

    @Test
    fun `output tokens are capped to remaining token budget`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps(tokenLimit = 4096)
            tokenCount = 3500
            generateFlow = { flow { emit(NanoStreamEvent.TextDelta("ok")) } }
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        client.streamChat(userRequest(maxTokens = 1024)).toList()
        assertEquals(596, backend.generateCalls.single().second.maxOutputTokens)

        backend.tokenCount = 2800
        client.streamChat(userRequest(maxTokens = 5000)).toList()
        assertEquals(1296, backend.generateCalls.last().second.maxOutputTokens)
    }

    @Test
    fun `context overflow fails without calling generate`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps(tokenLimit = 4096)
            tokenCount = 4096
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        val error = runCatching { client.streamChat(userRequest()).toList() }.exceptionOrNull()

        assertTrue(error is IOException)
        assertTrue(error!!.message!!.contains("context limit"))
        assertTrue(backend.generateCalls.isEmpty())
    }

    @Test
    fun `error mapper handles quota background and generic errors`() {
        val busy = NanoErrorMapper.userMessage(
            NanoException(NanoErrorCodes.BUSY, retryDelayMs = 1500L, message = "busy"),
        )
        assertTrue(busy.contains("busy", ignoreCase = true))
        assertTrue(busy.contains("retry", ignoreCase = true))
        assertTrue(busy.contains("2s"))

        val battery = NanoErrorMapper.userMessage(
            NanoException(NanoErrorCodes.BATTERY_QUOTA, message = "quota"),
        )
        assertTrue(battery.contains("battery quota", ignoreCase = true))
        assertTrue(battery.contains("Local server"))

        val background = NanoErrorMapper.userMessage(
            NanoException(NanoErrorCodes.BACKGROUND_BLOCKED, message = "blocked"),
        )
        assertTrue(background.contains("foreground", ignoreCase = true))

        val genericNano = NanoErrorMapper.userMessage(NanoException(message = "boom"))
        assertTrue(genericNano.contains("boom"))
        assertTrue(genericNano.contains("Settings → Gemini Nano (AICore) for status."))
        val generic = NanoErrorMapper.userMessage(IllegalStateException("other"))
        assertTrue(generic.contains("other"))
        assertTrue(generic.contains("Settings → Gemini Nano (AICore) for status."))
        assertNull(NanoErrorMapper.retryDelaySeconds(null))

        listOf(
            NanoErrorCodes.NOT_AVAILABLE,
            NanoErrorCodes.NEEDS_SYSTEM_UPDATE,
            NanoErrorCodes.FEATURE_NOT_FOUND,
            NanoErrorCodes.AICORE_INCOMPATIBLE,
        ).forEach { code ->
            val message = NanoErrorMapper.userMessage(NanoException(code, message = "detail"))
            assertTrue(message.contains("unavailable"))
            assertTrue(message.contains("update"))
            assertTrue(message.endsWith("open Settings → Gemini Nano (AICore) to check or update it."))
        }

        val disk = NanoErrorMapper.userMessage(NanoErrorCodes.NOT_ENOUGH_DISK_SPACE, "disk")
        assertEquals(
            "Not enough free storage to download Gemini Nano; free space and retry in Settings → Gemini Nano (AICore).",
            disk,
        )
        val tooLarge = NanoErrorMapper.userMessage(NanoErrorCodes.REQUEST_TOO_LARGE, "big")
        assertEquals(
            "Gemini Nano request is too large for the model context; shorten the prompt or switch provider in Settings.",
            tooLarge,
        )
        val tooSmall = NanoErrorMapper.userMessage(NanoErrorCodes.REQUEST_TOO_SMALL, "small")
        assertEquals(
            "Gemini Nano request is too small; add more input and retry, or switch provider in Settings.",
            tooSmall,
        )
    }

    private fun NanoErrorMapper.userMessage(code: String, errorMessage: String): String =
        userMessage(NanoException(code = code, message = errorMessage))

    @Test
    fun `streamChat surfaces NanoException as friendly IOException`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps()
            generateFlow = {
                flow { throw NanoException(NanoErrorCodes.BUSY, retryDelayMs = 2000L, message = "busy") }
            }
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        val error = runCatching { client.streamChat(userRequest()).toList() }.exceptionOrNull()

        assertTrue(error is IOException)
        assertTrue(error!!.message!!.contains("busy", ignoreCase = true))
        assertTrue(error.message!!.contains("2s"))
    }

    @Test
    fun `streamChat rethrows cancellation without wrapping`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = availableCaps()
            generateFlow = { flow { throw CancellationException("cancelled") } }
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()

        val error = runCatching { client.streamChat(userRequest()).toList() }.exceptionOrNull()

        assertTrue(error is CancellationException)
    }

    @Test
    fun `providerInfoFlow emits availability updates as manager state changes`() = runTest {
        val backend = FakeNanoBackend().apply {
            capabilities[stable] = NanoCapabilities(
                status = NanoFeatureStatus.DOWNLOADABLE,
                config = stable,
            )
        }
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        manager.refresh()
        val infos = mutableListOf<LlmProviderInfo>()

        val job = launch { client.providerInfoFlow().collect { infos += it } }
        runCurrent()
        assertEquals(LlmProviderAvailability.DOWNLOADABLE, infos.last().availability)
        assertFalse(infos.last().toolCallingSupported)

        backend.capabilities[stable] = availableCaps(functionCalling = true)
        manager.refresh()
        runCurrent()
        assertEquals(LlmProviderAvailability.AVAILABLE, infos.last().availability)
        assertTrue(infos.last().toolCallingSupported)
        job.cancel()
    }

    @Test
    fun `providerInfoFlow emits distinct unavailable downloading and available transitions`() = runTest {
        val progressGate = CompletableDeferred<Unit>()
        val completionGate = CompletableDeferred<Unit>()
        val backend = FakeNanoBackend()
        val manager = NanoModelManager(backend)
        val client = NanoLlmClient(backend, manager)
        val infos = mutableListOf<LlmProviderInfo>()

        val job = launch { client.providerInfoFlow().collect { infos += it } }
        runCurrent()
        assertEquals(listOf(LlmProviderAvailability.UNAVAILABLE), infos.map { it.availability })

        backend.capabilities[stable] = NanoCapabilities(
            status = NanoFeatureStatus.DOWNLOADABLE,
            config = stable,
        )
        manager.refresh()
        runCurrent()
        assertEquals(LlmProviderAvailability.DOWNLOADABLE, infos.last().availability)

        backend.downloadFlow = flow {
            emit(NanoDownloadEvent.Started(100L))
            emit(NanoDownloadEvent.Progress(25L, 100L))
            progressGate.await()
            emit(NanoDownloadEvent.Progress(50L, 100L))
            completionGate.await()
            emit(NanoDownloadEvent.Completed)
        }
        val downloadJob = launch { manager.download() }
        runCurrent()
        assertEquals(LlmProviderAvailability.DOWNLOADING, infos.last().availability)
        val downloadingEmissionCount = infos.size

        progressGate.complete(Unit)
        runCurrent()
        assertEquals(downloadingEmissionCount, infos.size)
        assertEquals(LlmProviderAvailability.DOWNLOADING, infos.last().availability)

        backend.capabilities[stable] = availableCaps(functionCalling = true)
        completionGate.complete(Unit)
        downloadJob.join()
        runCurrent()
        assertEquals(LlmProviderAvailability.AVAILABLE, infos.last().availability)
        assertTrue(infos.last().toolCallingSupported)
        assertEquals(
            listOf(
                LlmProviderAvailability.UNAVAILABLE,
                LlmProviderAvailability.DOWNLOADABLE,
                LlmProviderAvailability.DOWNLOADING,
                LlmProviderAvailability.AVAILABLE,
            ),
            infos.map { it.availability },
        )
        job.cancel()
    }
}

package com.redline.reprobe8.llm

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class LlmClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: LlmClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = LlmClient(baseUrl = server.url("/v1").toString())
    }

    @After
    fun tearDown() {
        client.close()
        server.shutdown()
    }

    @Test
    fun `default http client uses contract timeouts`() {
        val http = LlmClient.defaultHttpClient()
        assertEquals(15_000L, http.connectTimeoutMillis.toLong())
        assertEquals(300_000L, http.readTimeoutMillis.toLong())
        assertEquals(30_000L, http.writeTimeoutMillis.toLong())
    }

    @Test
    fun `health is online for 200 status ok`() = runBlocking {
        server.enqueue(jsonResponse("""{"status":"ok"}"""))

        assertEquals(ServerStatus.ONLINE, client.checkHealth())
        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("/health", recorded.path)
    }

    @Test
    fun `health is offline for error response and unreachable server`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(ServerStatus.OFFLINE, client.checkHealth())
        assertEquals("/health", server.takeRequest().path)

        server.shutdown()
        assertEquals(ServerStatus.OFFLINE, client.checkHealth())
    }

    @Test
    fun `health flow polls repeatedly and recovers when server comes back`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(jsonResponse("""{"status":"ok"}"""))

        val statuses = client.healthFlow(pollIntervalMs = 10L).take(2).toList()

        assertEquals(listOf(ServerStatus.OFFLINE, ServerStatus.ONLINE), statuses)
        assertEquals("/health", server.takeRequest().path)
        assertEquals("/health", server.takeRequest().path)
    }

    @Test
    fun `fetchModels reads openai list and merges status from root models endpoint`() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"data":[{"id":"Qwen3.5-2B-IQ4_NL"},{"id":"Qwen3.5-4B-IQ4_NL"},{"id":"gemma-4-E2B-it-Q4_K_M"},{"id":"gemma-4-E4B-it-Q4_0"}]}""",
            ),
        )
        server.enqueue(
            jsonResponse(
                """{"data":[
                    {"id":"Qwen3.5-2B-IQ4_NL","status":{"value":"loaded"}},
                    {"id":"Qwen3.5-4B-IQ4_NL","status":{"value":"sleeping"}},
                    {"id":"gemma-4-E2B-it-Q4_K_M","status":{"value":"unloaded"}},
                    {"id":"gemma-4-E4B-it-Q4_0","status":{"value":"loaded"}}
                ]}""",
            ),
        )

        val models = client.fetchModels()

        assertEquals(
            listOf("Qwen3.5-2B-IQ4_NL", "Qwen3.5-4B-IQ4_NL", "gemma-4-E2B-it-Q4_K_M", "gemma-4-E4B-it-Q4_0"),
            models.map { it.id },
        )
        assertEquals(
            listOf(16384, 16384, 16384, 8192),
            models.map { it.contextLimit },
        )
        assertEquals(
            listOf(ModelLoadStatus.LOADED, ModelLoadStatus.SLEEPING, ModelLoadStatus.UNLOADED, ModelLoadStatus.LOADED),
            models.map { it.status },
        )
        assertEquals("/v1/models", server.takeRequest().path)
        assertEquals("/models", server.takeRequest().path)
    }

    @Test
    fun `fetchModels falls back to exact model ids when server endpoints fail`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(404))

        val models = client.fetchModels()

        assertEquals(
            listOf("Qwen3.5-2B-IQ4_NL", "Qwen3.5-4B-IQ4_NL", "gemma-4-E2B-it-Q4_K_M", "gemma-4-E4B-it-Q4_0"),
            models.map { it.id },
        )
        assertEquals(models.map { it.id }, FALLBACK_MODELS.map { it.id })
        assertTrue(models.all { it.status == ModelLoadStatus.UNKNOWN })
        assertEquals(8192, models.first { it.id == "gemma-4-E4B-it-Q4_0" }.contextLimit)
        assertEquals("8k", models.first { it.id == "gemma-4-E4B-it-Q4_0" }.contextLabel)
        assertEquals("16k", models.first { it.id == "Qwen3.5-2B-IQ4_NL" }.contextLabel)
    }

    @Test
    fun `fetchModels matches status keys by exact id or normalized filename only`() = runBlocking {
        server.enqueue(
            jsonResponse(
                """{"data":[
                    {"id":"Qwen3.5-4B-IQ4_NL"},
                    {"id":"gemma-4-E4B-it-Q4_0"},
                    {"id":"Qwen3.5-2B-IQ4_NL"},
                    {"id":"exact-model"}
                ]}""",
            ),
        )
        server.enqueue(
            jsonResponse(
                """{"data":[
                    {"id":"Qwen3.5-4B","status":{"value":"loaded"}},
                    {"id":"Qwen3.5-4B-IQ4_NL-extra","status":{"value":"loaded"}},
                    {"id":"models/gemma-4-E4B-it-Q4_0.gguf","status":{"value":"loaded"}},
                    {"id":"/opt/models/Qwen3.5-2B-IQ4_NL.gguf","status":{"value":"sleeping"}},
                    {"id":"exact-model","status":{"value":"unloaded"}}
                ]}""",
            ),
        )

        val models = client.fetchModels()

        assertEquals(
            listOf(
                ModelLoadStatus.UNKNOWN,
                ModelLoadStatus.LOADED,
                ModelLoadStatus.SLEEPING,
                ModelLoadStatus.UNLOADED,
            ),
            models.map { it.status },
        )
    }

    @Test
    fun `streamChat splits reasoning_content and content deltas from sse`() = runBlocking {
        server.enqueue(
            sseResponse(
                """{"choices":[{"delta":{"role":"assistant","reasoning_content":"Let me "}}]}""",
                """{"choices":[{"delta":{"reasoning_content":"think."}}]}""",
                """{"choices":[{"delta":{"content":"Hello"}}]}""",
                """{"choices":[{"delta":{"content":" world"}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"stop"}]}""",
                "[DONE]",
            ),
        )

        val events = client.streamChat(
            ChatRequest(
                model = "Qwen3.5-2B-IQ4_NL",
                messages = listOf(ChatMessage.system("be brief"), ChatMessage.user("hi")),
                maxTokens = 1024,
            ),
        ).toList()

        assertEquals(
            listOf(
                ChatStreamEvent.ReasoningDelta("Let me "),
                ChatStreamEvent.ReasoningDelta("think."),
                ChatStreamEvent.ContentDelta("Hello"),
                ChatStreamEvent.ContentDelta(" world"),
                ChatStreamEvent.Completed(
                    finishReason = "stop",
                    contentChars = 11,
                    reasoningChars = 13,
                    truncated = false,
                    suggestedMaxTokens = null,
                ),
            ),
            events,
        )

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer local", recorded.getHeader("Authorization"))
        assertTrue(recorded.getHeader("Accept")!!.contains("text/event-stream"))
        val body = Json.parseToJsonElement(recorded.body.readUtf8()).jsonObject
        assertEquals("Qwen3.5-2B-IQ4_NL", body.getValue("model").jsonPrimitive.content)
        assertTrue(body.getValue("stream").jsonPrimitive.boolean)
        assertEquals(1024, body.getValue("max_tokens").jsonPrimitive.int)
        val messages = body.getValue("messages").jsonArray
        assertEquals(2, messages.size)
        assertEquals("system", messages[0].jsonObject.getValue("role").jsonPrimitive.content)
        assertEquals("be brief", messages[0].jsonObject.getValue("content").jsonPrimitive.content)
        assertEquals("user", messages[1].jsonObject.getValue("role").jsonPrimitive.content)
        assertEquals("hi", messages[1].jsonObject.getValue("content").jsonPrimitive.content)
    }

    @Test
    fun `streamChat also reads message reasoning_content fallback field`() = runBlocking {
        server.enqueue(
            sseResponse(
                """{"choices":[{"message":{"reasoning_content":"Plan","content":"Done"},"finish_reason":"stop"}]}""",
                "[DONE]",
            ),
        )

        val events = client.streamChat(
            ChatRequest(model = "Qwen3.5-2B-IQ4_NL", messages = listOf(ChatMessage.user("go"))),
        ).toList()

        assertEquals(
            listOf(
                ChatStreamEvent.ReasoningDelta("Plan"),
                ChatStreamEvent.ContentDelta("Done"),
                ChatStreamEvent.Completed(
                    finishReason = "stop",
                    contentChars = 4,
                    reasoningChars = 4,
                    truncated = false,
                    suggestedMaxTokens = null,
                ),
            ),
            events,
        )
    }

    @Test
    fun `low max_tokens reasoning-only stream emits truncation flag with retry suggestion`() = runBlocking {
        server.enqueue(
            sseResponse(
                """{"choices":[{"delta":{"reasoning_content":"Step 1. Step 2. I should answer"}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"length"}]}""",
                "[DONE]",
            ),
        )

        val events = client.streamChat(
            ChatRequest(
                model = "Qwen3.5-2B-IQ4_NL",
                messages = listOf(ChatMessage.user("solve it")),
                maxTokens = 64,
            ),
        ).toList()

        assertTrue(events.none { it is ChatStreamEvent.ContentDelta })
        val completed = events.filterIsInstance<ChatStreamEvent.Completed>().single()
        assertEquals(0, completed.contentChars)
        assertTrue(completed.reasoningChars > 0)
        assertTrue(completed.truncated)
        assertEquals(1024, completed.suggestedMaxTokens)
        assertEquals("length", completed.finishReason)

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(64, body.getValue("max_tokens").jsonPrimitive.int)
        assertTrue(isBelowRecommendedTokenFloor(64))
        assertFalse(isBelowRecommendedTokenFloor(512))
        assertFalse(isBelowRecommendedTokenFloor(1024))
    }

    @Test
    fun `streamChat completes on finish_reason without done when server keeps sse open`() = runBlocking {
        val serverSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true, name = "hanging-sse-server") {
            try {
                serverSocket.accept().use { socket ->
                    val input = socket.getInputStream()
                    val header = StringBuilder()
                    var tail = 0
                    while (true) {
                        val b = input.read()
                        if (b < 0) break
                        header.append(b.toChar())
                        tail = (tail shl 8) or (b and 0xFF)
                        if (tail == 0x0D0A0D0A) break
                    }
                    val contentLength = Regex("(?i)content-length:\\s*(\\d+)")
                        .find(header.toString())
                        ?.groupValues
                        ?.get(1)
                        ?.toIntOrNull() ?: 0
                    var remaining = contentLength
                    val buffer = ByteArray(4096)
                    while (remaining > 0) {
                        val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                        if (read < 0) break
                        remaining -= read
                    }
                    val output = socket.getOutputStream()
                    output.write(
                        "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n"
                            .toByteArray(),
                    )
                    val event = (
                        "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"thinking\"}}]}\n\n" +
                            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                        ).toByteArray()
                    output.write("${Integer.toHexString(event.size)}\r\n".toByteArray())
                    output.write(event)
                    output.write("\r\n".toByteArray())
                    output.flush()
                    // Keep the SSE connection open with no [DONE] and no terminal chunk.
                    Thread.sleep(5_000)
                }
            } catch (_: Exception) {
                // Socket closed by test teardown.
            }
        }
        val hangingClient = LlmClient(baseUrl = "http://127.0.0.1:${serverSocket.localPort}/v1")
        try {
            val events = withTimeout(2_000L) {
                hangingClient.streamChat(
                    ChatRequest(model = "Qwen3.5-2B-IQ4_NL", messages = listOf(ChatMessage.user("hi"))),
                ).toList()
            }
            assertEquals(ChatStreamEvent.ReasoningDelta("thinking"), events.first())
            val completed = events.filterIsInstance<ChatStreamEvent.Completed>().single()
            assertEquals("stop", completed.finishReason)
            assertTrue(completed.truncated)
            assertEquals(1024, completed.suggestedMaxTokens)
        } finally {
            hangingClient.close()
            serverSocket.close()
        }
    }

    @Test
    fun `streamChat serializes tools and accumulates streamed tool call deltas`() = runBlocking {
        server.enqueue(
            sseResponse(
                """{"choices":[{"delta":{"role":"assistant","tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"network_tcp_probe","arguments":"{\"host\":\"127.0.0.1\","}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"port\":8080}"}}]}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
                "[DONE]",
            ),
        )

        val tools = listOf(
            LlmToolSpec(
                function = LlmFunctionSpec(
                    name = "network_tcp_probe",
                    description = "Probe a scoped TCP port",
                    parameters = buildJsonObject {
                        put("type", "object")
                    },
                ),
            ),
        )
        val events = client.streamChat(
            ChatRequest(
                model = "Qwen3.5-4B-IQ4_NL",
                messages = listOf(
                    ChatMessage.system("sys"),
                    ChatMessage.user("probe it"),
                    ChatMessage.assistantToolCalls(
                        listOf(
                            LlmToolCall(
                                id = "old_call",
                                function = LlmFunctionCall(name = "usb_descriptors", arguments = "{}"),
                            ),
                        ),
                    ),
                    ChatMessage.tool("old_call", "no devices"),
                ),
                tools = tools,
            ),
        ).toList()

        val deltas = events.filterIsInstance<ChatStreamEvent.ToolCallDelta>()
        assertEquals(listOf(0, 0), deltas.map { it.index })
        assertEquals("call_1", deltas.first().id)
        assertEquals("network_tcp_probe", deltas.first().name)
        val completed = events.filterIsInstance<ChatStreamEvent.Completed>().single()
        assertEquals(
            listOf(
                LlmToolCall(
                    id = "call_1",
                    function = LlmFunctionCall(
                        name = "network_tcp_probe",
                        arguments = """{"host":"127.0.0.1","port":8080}""",
                    ),
                ),
            ),
            completed.toolCalls,
        )

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val wireTools = body.getValue("tools").jsonArray
        assertEquals(1, wireTools.size)
        assertEquals(
            "network_tcp_probe",
            wireTools[0].jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content,
        )
        val messages = body.getValue("messages").jsonArray
        val assistantToolCall = messages[2].jsonObject
        assertEquals("old_call", assistantToolCall.getValue("tool_calls").jsonArray[0].jsonObject.getValue("id").jsonPrimitive.content)
        val toolMessage = messages[3].jsonObject
        assertEquals("tool", toolMessage.getValue("role").jsonPrimitive.content)
        assertEquals("old_call", toolMessage.getValue("tool_call_id").jsonPrimitive.content)
    }

    @Test
    fun `streamChat preserves whitespace-only tool argument fragments`() = runBlocking {
        server.enqueue(
            sseResponse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_ws","type":"function","function":{"name":"echo","arguments":"{\"text\":\"hello"}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":" "}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"world\"}"}}]}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
                "[DONE]",
            ),
        )
        val events = client.streamChat(
            ChatRequest(
                model = "Qwen3.5-4B-IQ4_NL",
                messages = listOf(ChatMessage.user("echo")),
                tools = listOf(
                    LlmToolSpec(
                        function = LlmFunctionSpec(
                            name = "echo",
                            description = "echo",
                            parameters = buildJsonObject { put("type", "object") },
                        ),
                    ),
                ),
            ),
        ).toList()
        val deltas = events.filterIsInstance<ChatStreamEvent.ToolCallDelta>()
        assertEquals(listOf(" ", "world\"}"), deltas.drop(1).map { it.argumentsDelta })
        val completed = events.filterIsInstance<ChatStreamEvent.Completed>().single()
        assertEquals("""{"text":"hello world"}""", completed.toolCalls.single().function.arguments)
    }

    @Test
    fun `reasoning plus tool calls is not reported as truncated`() = runBlocking {
        server.enqueue(
            sseResponse(
                """{"choices":[{"delta":{"reasoning_content":"thinking"}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"usb.descriptors","arguments":"{}"}}]}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
                "[DONE]",
            ),
        )
        val events = client.streamChat(
            ChatRequest(
                model = "Qwen3.5-4B-IQ4_NL",
                messages = listOf(ChatMessage.user("run")),
                tools = listOf(
                    LlmToolSpec(
                        function = LlmFunctionSpec(
                            name = "usb.descriptors",
                            description = "usb",
                            parameters = buildJsonObject { put("type", "object") },
                        ),
                    ),
                ),
            ),
        ).toList()
        val completed = events.filterIsInstance<ChatStreamEvent.Completed>().single()
        assertFalse(completed.truncated)
        assertNull(completed.suggestedMaxTokens)
        assertEquals("usb.descriptors", completed.toolCalls.single().function.name)
    }

    @Test
    fun `requests without tools omit tools and tool fields`() = runBlocking {
        server.enqueue(
            sseResponse(
                """{"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}""",
                "[DONE]",
            ),
        )
        client.streamChat(
            ChatRequest(
                model = "Qwen3.5-2B-IQ4_NL",
                messages = listOf(ChatMessage.user("hi")),
            ),
        ).toList()
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertFalse(body.containsKey("tools"))
        val message = body.getValue("messages").jsonArray[0].jsonObject
        assertFalse(message.containsKey("tool_calls"))
        assertFalse(message.containsKey("tool_call_id"))
    }

    @Test
    fun `streamChat preserves multiple tool calls from message payload without indexes`() = runBlocking {
        server.enqueue(
            sseResponse(
                """{"choices":[{"message":{"role":"assistant","tool_calls":[{"id":"a","type":"function","function":{"name":"first","arguments":"{}"}},{"id":"b","type":"function","function":{"name":"second","arguments":"{\"x\":1}"}}]},"finish_reason":"tool_calls"}]}""",
                "[DONE]",
            ),
        )
        val events = client.streamChat(
            ChatRequest(
                model = "Qwen3.5-4B-IQ4_NL",
                messages = listOf(ChatMessage.user("go")),
                tools = listOf(
                    LlmToolSpec(
                        function = LlmFunctionSpec(
                            name = "first",
                            description = "first",
                            parameters = buildJsonObject { put("type", "object") },
                        ),
                    ),
                ),
            ),
        ).toList()
        val completed = events.filterIsInstance<ChatStreamEvent.Completed>().single()
        assertEquals(listOf("a", "b"), completed.toolCalls.map { it.id })
        assertEquals(listOf("first", "second"), completed.toolCalls.map { it.function.name })
        assertEquals("""{"x":1}""", completed.toolCalls[1].function.arguments)
    }

    @Test
    fun `streamChat surfaces malformed sse chunk as failure`() = runBlocking {
        server.enqueue(
            sseResponse(
                "{not-json",
                "[DONE]",
            ),
        )

        try {
            client.streamChat(
                ChatRequest(model = "Qwen3.5-2B-IQ4_NL", messages = listOf(ChatMessage.user("hi"))),
            ).toList()
            fail("expected IOException for malformed SSE chunk")
        } catch (e: IOException) {
            assertNotNull(e.message)
            assertTrue("message should mention malformed chunk: ${e.message}", e.message!!.contains("Malformed SSE chunk"))
        }
    }

    @Test
    fun `streamChat surfaces http error responses as failure`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("model failed to load"))

        try {
            client.streamChat(
                ChatRequest(model = "Qwen3.5-4B-IQ4_NL", messages = listOf(ChatMessage.user("hi"))),
            ).toList()
            fail("expected IOException for HTTP 500")
        } catch (e: IOException) {
            assertNotNull(e.message)
            assertTrue("message should mention HTTP 500: ${e.message}", e.message!!.contains("500"))
        }
    }

    @Test
    fun `context limits use 8k for gemma-4-E4B and 16k for all other models`() = runBlocking {
        assertEquals(8192, ContextTrimmer.contextLimitFor("gemma-4-E4B-it-Q4_0"))
        assertEquals(16384, ContextTrimmer.contextLimitFor("gemma-4-E2B-it-Q4_K_M"))
        assertEquals(16384, ContextTrimmer.contextLimitFor("Qwen3.5-2B-IQ4_NL"))
        assertEquals(16384, ContextTrimmer.contextLimitFor("Qwen3.5-4B-IQ4_NL"))
        assertEquals(16384, ContextTrimmer.contextLimitFor("some-other-model"))
        assertTrue(ContextTrimmer.safeContextBudgetFor("gemma-4-E4B-it-Q4_0") < 8192)
        assertTrue(ContextTrimmer.safeContextBudgetFor("Qwen3.5-2B-IQ4_NL") < 16384)

        val shortChat = listOf(
            ChatMessage.system("sys"),
            ChatMessage.user("hello"),
            ChatMessage.assistant("hi"),
        )
        assertEquals(shortChat, ContextTrimmer.trim(shortChat, "gemma-4-E4B-it-Q4_0"))
        assertEquals(shortChat, ContextTrimmer.trim(shortChat, "Qwen3.5-2B-IQ4_NL"))
    }

    @Test
    fun `context trimmer preserves system prompt and drops oldest pairs for 8k and 16k budgets`() = runBlocking {
        val system = ChatMessage.system("sys")
        val history = (0 until 12).flatMap { i ->
            listOf(
                ChatMessage.user("u$i:" + "a".repeat(4000)),
                ChatMessage.assistant("a$i:" + "b".repeat(4000)),
            )
        }
        val full = listOf(system) + history

        val trimmed8k = ContextTrimmer.trim(full, "gemma-4-E4B-it-Q4_0")
        val trimmed16k = ContextTrimmer.trim(full, "Qwen3.5-2B-IQ4_NL")

        assertEquals(system, trimmed8k.first())
        assertEquals(system, trimmed16k.first())
        assertTrue("8k result must be trimmed", trimmed8k.size < full.size)
        assertTrue("16k result must be trimmed", trimmed16k.size < full.size)
        assertEquals("8k keeps system + last 3 pairs", 1 + 6, trimmed8k.size)
        assertEquals("16k keeps system + last 7 pairs", 1 + 14, trimmed16k.size)
        assertTrue(trimmed8k[1].content.startsWith("u9:"))
        assertEquals("a11:" + "b".repeat(4000), trimmed8k.last().content)
        assertTrue(trimmed16k[1].content.startsWith("u5:"))
        assertEquals("a11:" + "b".repeat(4000), trimmed16k.last().content)
        assertTrue(
            ContextTrimmer.estimateTokens(trimmed8k) <= ContextTrimmer.safeContextBudgetFor("gemma-4-E4B-it-Q4_0"),
        )
        assertTrue(
            ContextTrimmer.estimateTokens(trimmed16k) <= ContextTrimmer.safeContextBudgetFor("Qwen3.5-2B-IQ4_NL"),
        )
        assertEquals(full, listOf(system) + history)
    }

    @Test
    fun `context trimmer truncates an oversized single message to stay under budget`() = runBlocking {
        val system = ChatMessage.system("sys")
        val huge = ChatMessage.user("x".repeat(40_000))
        val budget = ContextTrimmer.safeContextBudgetFor("gemma-4-E4B-it-Q4_0")

        val trimmed = ContextTrimmer.trim(listOf(system, huge), "gemma-4-E4B-it-Q4_0")

        assertEquals(2, trimmed.size)
        assertEquals(system, trimmed.first())
        assertTrue(trimmed.last().content.startsWith("x"))
        assertTrue(trimmed.last().content.length < 40_000)
        assertTrue(ContextTrimmer.estimateTokens(trimmed) <= budget)
    }

    private fun jsonResponse(body: String): MockResponse =
        MockResponse()
            .setHeader("Content-Type", "application/json")
            .setBody(body)

    private fun sseResponse(vararg dataEvents: String): MockResponse =
        MockResponse()
            .setHeader("Content-Type", "text/event-stream")
            .setBody(dataEvents.joinToString("") { "data: $it\n\n" })
}

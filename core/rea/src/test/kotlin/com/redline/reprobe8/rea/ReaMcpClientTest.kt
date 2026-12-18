package com.redline.reprobe8.rea

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReaMcpClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `connect initializes session sends initialized notification and lists tools`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setHeader("Mcp-Session-Id", "sess-1")
                .setBody("event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\",\"serverInfo\":{\"name\":\"rea\",\"version\":\"7.0.0\"}}}\n\n"),
        )
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"rea_status\",\"description\":\"Check providers\"},{\"name\":\"rea_find_tools\",\"description\":\"Find tools\"}]}}"),
        )

        val client = ReaMcpClient(server.url("/mcp").toString())
        val result = client.connect()
        assertTrue(result is McpResult.Success)
        val tools = (result as McpResult.Success).value
        assertEquals(listOf("rea_status", "rea_find_tools"), tools.map { it.name })

        val initRequest = server.takeRequest()
        assertEquals("POST", initRequest.method)
        assertEquals("/mcp", initRequest.path)
        assertTrue(initRequest.getHeader("Accept")!!.contains("application/json"))
        assertTrue(initRequest.getHeader("Accept")!!.contains("text/event-stream"))
        val initBody = Json.parseToJsonElement(initRequest.body.readUtf8()).jsonObject
        assertEquals("initialize", initBody.getValue("method").jsonPrimitive.content)

        val notification = server.takeRequest()
        assertEquals("sess-1", notification.getHeader("Mcp-Session-Id"))
        assertEquals(
            "notifications/initialized",
            Json.parseToJsonElement(notification.body.readUtf8()).jsonObject.getValue("method").jsonPrimitive.content,
        )

        val listRequest = server.takeRequest()
        assertEquals("sess-1", listRequest.getHeader("Mcp-Session-Id"))
        assertEquals(
            "tools/list",
            Json.parseToJsonElement(listRequest.body.readUtf8()).jsonObject.getValue("method").jsonPrimitive.content,
        )
    }

    @Test
    fun `callTool parses json result and returns text content`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Mcp-Session-Id", "sess-2")
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}"),
        )
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"rea_status\",\"description\":\"Check\"}]}}"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"REA ready\"}]}}"),
        )

        val client = ReaMcpClient(server.url("/mcp").toString())
        assertTrue(client.connect() is McpResult.Success)
        val callResult = client.callTool("rea_status", """{"verbose":true}""")
        assertTrue(callResult is McpResult.Success)
        assertEquals("REA ready", (callResult as McpResult.Success).value)

        server.takeRequest(); server.takeRequest(); server.takeRequest()
        val callRequest = server.takeRequest()
        val callBody = Json.parseToJsonElement(callRequest.body.readUtf8()).jsonObject
        assertEquals("tools/call", callBody.getValue("method").jsonPrimitive.content)
        val params = callBody.getValue("params").jsonObject
        assertEquals("rea_status", params.getValue("name").jsonPrimitive.content)
        assertTrue(params.getValue("arguments").jsonObject.getValue("verbose").jsonPrimitive.content == "true")
    }

    @Test
    fun `reports json rpc errors and bad arguments without throwing`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32603,\"message\":\"provider unavailable\"}}"),
        )
        val client = ReaMcpClient(server.url("/mcp").toString())
        val result = client.connect()
        assertTrue(result is McpResult.Failure)
        assertTrue((result as McpResult.Failure).message.contains("provider unavailable"))

        val second = ReaMcpClient(server.url("/mcp").toString())
        val bad = second.callTool("rea_status", "not json")
        assertTrue(bad is McpResult.Failure)
    }

    @Test
    fun `listTools follows nextCursor and sends protocol version header`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Mcp-Session-Id", "sess-page")
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\"}}"),
        )
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"rea_status\"}],\"nextCursor\":\"page-2\"}}"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":[{\"name\":\"rea_find_tools\",\"description\":\"search\"}]}}"),
        )

        val client = ReaMcpClient(server.url("/mcp").toString())
        val result = client.connect()
        assertTrue(result is McpResult.Success)
        assertEquals(listOf("rea_status", "rea_find_tools"), (result as McpResult.Success).value.map { it.name })

        repeat(3) { server.takeRequest() }
        val secondPage = server.takeRequest()
        assertEquals("2025-03-26", secondPage.getHeader("MCP-Protocol-Version"))
        val secondPageBody = Json.parseToJsonElement(secondPage.body.readUtf8()).jsonObject
        assertEquals(
            "page-2",
            secondPageBody.getValue("params").jsonObject.getValue("cursor").jsonPrimitive.content,
        )
    }

    @Test
    fun `sse response ignores notifications and selects the matching response id`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Mcp-Session-Id", "sess-sse")
                .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    "event: message\n" +
                        "data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}\n\n",
                ),
        )
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    "event: message\n" +
                        "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\",\"params\":{\"level\":\"info\"}}\n\n" +
                        "event: message\n" +
                        "data: {\"jsonrpc\":\"2.0\",\"id\":99,\"result\":{\"tools\":[{\"name\":\"wrong\"}]}}\n\n" +
                        "event: message\n" +
                        "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"rea_status\"}]}}\n\n",
                ),
        )

        val client = ReaMcpClient(server.url("/mcp").toString())
        val result = client.connect()
        assertTrue(result is McpResult.Success)
        assertEquals(listOf("rea_status"), (result as McpResult.Success).value.map { it.name })
    }

    @Test
    fun `disconnect sends delete with session and clears local state`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Mcp-Session-Id", "sess-del")
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}"),
        )
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}"),
        )
        server.enqueue(MockResponse().setResponseCode(200))

        val client = ReaMcpClient(server.url("/mcp").toString())
        assertTrue(client.connect() is McpResult.Success)
        assertTrue(client.disconnect() is McpResult.Success)
        repeat(3) { server.takeRequest() }
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("/mcp", delete.path)
        assertEquals("sess-del", delete.getHeader("Mcp-Session-Id"))
        assertTrue(client.listTools() is McpResult.Failure)
        assertTrue(client.callTool("rea_status") is McpResult.Failure)
    }

    @Test
    fun `http error status and isError tool result are surfaced`() {
        server.enqueue(MockResponse().setResponseCode(503).setBody("session draining"))
        val client = ReaMcpClient(server.url("/mcp").toString())
        val failed = client.connect()
        assertTrue(failed is McpResult.Failure)
        assertTrue((failed as McpResult.Failure).message.contains("HTTP 503"))
        assertTrue(failed.message.contains("session draining"))

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}"),
        )
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"isError\":true,\"content\":[{\"type\":\"text\",\"text\":\"bad target\"}]}}"),
        )
        val connected = ReaMcpClient(server.url("/mcp").toString())
        assertTrue(connected.connect() is McpResult.Success)
        val call = connected.callTool("rea_status", "{}")
        assertTrue(call is McpResult.Success)
        assertEquals("Tool error: bad target", (call as McpResult.Success).value)
    }

    @Test
    fun `404 on an active session clears state and asks for reconnect`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Mcp-Session-Id", "sess-exp")
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}"),
        )
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"rea_status\"}]}}"),
        )
        server.enqueue(MockResponse().setResponseCode(404).setBody("session not found"))

        val client = ReaMcpClient(server.url("/mcp").toString())
        assertTrue(client.connect() is McpResult.Success)
        val expired = client.callTool("rea_status", "{}")
        assertTrue(expired is McpResult.Failure)
        assertTrue((expired as McpResult.Failure).message.contains("session expired"))
        assertTrue(client.callTool("rea_status", "{}") is McpResult.Failure)
        assertTrue(client.listTools() is McpResult.Failure)
        assertTrue(client.disconnect() is McpResult.Success)
    }

    @Test
    fun `connect clears state when initialization notification fails`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Mcp-Session-Id", "sess-fail")
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}"),
        )
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))

        val client = ReaMcpClient(server.url("/mcp").toString())
        val result = client.connect()
        assertTrue(result is McpResult.Failure)
        assertTrue((result as McpResult.Failure).message.contains("HTTP 500"))
        assertTrue(client.listTools() is McpResult.Failure)
        assertTrue(client.disconnect() is McpResult.Success)
    }

    @Test
    fun `close marks client closed and only shuts down owned http client`() {
        val client = ReaMcpClient(server.url("/mcp").toString())
        client.close()

        val result = client.connect()
        assertTrue(result is McpResult.Failure)
        assertTrue(
            "post-close calls should fail with a closed-client error",
            (result as McpResult.Failure).message.contains("closed", ignoreCase = true),
        )
        val list = client.listTools()
        assertTrue(list is McpResult.Failure)
        assertTrue((list as McpResult.Failure).message.contains("closed", ignoreCase = true))

        val injected = OkHttpClient.Builder().build()
        try {
            val external = ReaMcpClient(server.url("/mcp").toString(), injected)
            external.close()
            assertFalse(
                "injected OkHttpClient must not be shut down by ReaMcpClient.close()",
                injected.dispatcher.executorService.isShutdown,
            )
        } finally {
            injected.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `rejects non loopback mcp endpoints before sending requests`() {
        for (endpoint in listOf("https://example.com/mcp/rea", "http://192.168.1.5:8080/mcp/rea")) {
            val client = ReaMcpClient(endpoint)
            val result = client.connect()
            assertTrue(result is McpResult.Failure)
            assertTrue((result as McpResult.Failure).message.contains("loopback", ignoreCase = true))
            assertTrue(client.callTool("rea_status") is McpResult.Failure)
        }
        val noSession = ReaMcpClient("https://example.com/mcp/rea")
        assertTrue(noSession.disconnect() is McpResult.Success)
    }
}

package com.redline.reprobe8.rea

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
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
}

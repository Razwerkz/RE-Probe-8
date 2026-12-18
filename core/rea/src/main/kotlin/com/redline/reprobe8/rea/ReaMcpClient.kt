package com.redline.reprobe8.rea

import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

sealed interface McpResult<out T> {
    data class Success<T>(val value: T) : McpResult<T>
    data class Failure(val message: String) : McpResult<Nothing>
}

data class McpTool(val name: String, val description: String)

/**
 * Minimal streamable-HTTP MCP client for a loopback REA bridge (for example a
 * local bridge at `/mcp/rea`, or a PC-hosted bridge through adb reverse).
 * Non-loopback endpoints are rejected.
 *
 * Follows the MCP lifecycle: initialize (captures Mcp-Session-Id and negotiated
 * protocol version), notifications/initialized, tools/list with cursor paging,
 * tools/call, and DELETE cleanup on [disconnect].
 */
class ReaMcpClient private constructor(
    private val endpointUrl: String,
    private val httpClient: OkHttpClient,
    private val ownsHttpClient: Boolean,
) {
    constructor(endpointUrl: String) : this(endpointUrl, defaultHttpClient(), ownsHttpClient = true)

    constructor(endpointUrl: String, httpClient: OkHttpClient) : this(endpointUrl, httpClient, ownsHttpClient = false)

    private val lock = Any()
    private var sessionId: String? = null
    private var protocolVersion: String = DEFAULT_PROTOCOL_VERSION
    private var initialized: Boolean = false
    private var closed: Boolean = false
    private var nextId = 1
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun connect(): McpResult<List<McpTool>> {
        synchronized(lock) {
            if (closed) return McpResult.Failure(CLIENT_CLOSED_ERROR)
            clearSession()
            nextId = 1
            val init = rpc(
                method = "initialize",
                params = buildJsonObject {
                    put("protocolVersion", DEFAULT_PROTOCOL_VERSION)
                    putJsonObject("capabilities") {}
                    putJsonObject("clientInfo") {
                        put("name", "REProbe8")
                        put("version", "0.1.0")
                    }
                },
            )
            if (init is McpResult.Failure) return init
            val initResult = init as McpResult.Success
            protocolVersion = (initResult.value as? JsonObject)
                ?.get("protocolVersion")
                ?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                ?.takeIf { it.isNotBlank() }
                ?: DEFAULT_PROTOCOL_VERSION
            initialized = true
            val notification = sendNotification(
                method = "notifications/initialized",
                params = buildJsonObject {},
            )
            if (notification is McpResult.Failure) {
                clearSession()
                return notification
            }
            val tools = listTools()
            if (tools is McpResult.Failure) clearSession()
            return tools
        }
    }

    fun listTools(): McpResult<List<McpTool>> {
        synchronized(lock) {
            if (closed) return McpResult.Failure(CLIENT_CLOSED_ERROR)
            if (!initialized) {
                return McpResult.Failure("REA bridge is not connected; connect first.")
            }
            val collected = mutableListOf<McpTool>()
            val seenCursors = mutableSetOf<String>()
            var cursor: String? = null
            var restartedAfterCursorError = false
            var pages = 0
            while (pages < MAX_LIST_PAGES) {
                pages++
                val params = buildJsonObject {
                    if (cursor != null) put("cursor", cursor)
                }
                when (val result = rpc("tools/list", params)) {
                    is McpResult.Failure -> {
                        if (cursor != null && !restartedAfterCursorError) {
                            // Catalog changed mid-listing: restart once without a cursor.
                            restartedAfterCursorError = true
                            cursor = null
                            collected.clear()
                            seenCursors.clear()
                            pages = 0
                            continue
                        }
                        return result
                    }
                    is McpResult.Success -> {
                        val obj = result.value as? JsonObject
                            ?: return McpResult.Failure("REA tools/list returned a non-object result.")
                        val tools = obj["tools"]?.let { element ->
                            runCatching { element.jsonArray }.getOrNull()
                        }?.mapNotNull { element ->
                            val tool = element as? JsonObject ?: return@mapNotNull null
                            val name = runCatching { tool["name"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                                ?: return@mapNotNull null
                            val description = runCatching {
                                tool["description"]?.jsonPrimitive?.contentOrNull
                            }.getOrNull().orEmpty()
                            McpTool(name = name, description = description)
                        }.orEmpty()
                        collected += tools
                        val nextCursor = runCatching {
                            obj["nextCursor"]?.jsonPrimitive?.contentOrNull
                        }.getOrNull()?.takeIf { it.isNotBlank() }
                        if (nextCursor == null) return McpResult.Success(collected)
                        if (!seenCursors.add(nextCursor)) {
                            return McpResult.Failure("REA tools/list repeated a pagination cursor.")
                        }
                        cursor = nextCursor
                    }
                }
            }
            return McpResult.Failure("REA tools/list exceeded $MAX_LIST_PAGES pages.")
        }
    }

    fun callTool(name: String, argumentsJson: String = "{}"): McpResult<String> {
        synchronized(lock) {
            if (closed) return McpResult.Failure(CLIENT_CLOSED_ERROR)
            if (!initialized) {
                return McpResult.Failure("REA bridge is not connected; connect first.")
            }
            val arguments = runCatching { json.parseToJsonElement(argumentsJson.ifBlank { "{}" }).jsonObject }.getOrNull()
                ?: return McpResult.Failure("Tool arguments must be a JSON object.")
            return when (
                val result = rpc(
                    method = "tools/call",
                    params = buildJsonObject {
                        put("name", name)
                        put("arguments", arguments)
                    },
                )
            ) {
                is McpResult.Failure -> result
                is McpResult.Success -> {
                    val payload = result.value as? JsonObject
                    val content = payload
                        ?.get("content")
                        ?.let { runCatching { it.jsonArray }.getOrNull() }
                        ?.mapNotNull { item ->
                            runCatching { (item as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }.getOrNull()
                        }
                        ?.joinToString("\n")
                    val text = content?.takeIf { it.isNotBlank() } ?: result.value.toString()
                    val isError = payload?.get("isError")?.let {
                        runCatching { it.jsonPrimitive.contentOrNull == "true" }.getOrNull()
                    } == true
                    McpResult.Success(if (isError) "Tool error: $text" else text)
                }
            }
        }
    }

    /** Ends the MCP session with DELETE /mcp and clears local session state. */
    fun disconnect(): McpResult<Unit> {
        synchronized(lock) {
            if (closed) return McpResult.Failure(CLIENT_CLOSED_ERROR)
            val hadSession = initialized || sessionId != null
            if (!hadSession) return McpResult.Success(Unit)
            val url = loopbackUrlOrNull(endpointUrl)
            if (url == null) {
                clearSession()
                return McpResult.Failure(LOOPBACK_ENDPOINT_ERROR)
            }
            val builder = Request.Builder()
                .url(url)
                .delete()
                .header("Accept", "application/json, text/event-stream")
            sessionId?.let { builder.header("Mcp-Session-Id", it) }
            if (initialized) builder.header("MCP-Protocol-Version", protocolVersion)
            return try {
                httpClient.newCall(builder.build()).execute().use { response ->
                    if (response.isSuccessful || response.code == 404) {
                        McpResult.Success(Unit)
                    } else {
                        McpResult.Failure(
                            "REA disconnect failed: HTTP ${response.code}",
                        )
                    }
                }
            } catch (error: Exception) {
                McpResult.Failure("REA disconnect failed: ${error.message ?: error::class.simpleName}")
            } finally {
                clearSession()
            }
        }
    }

    /** Releases the session and shuts down the internally owned default HTTP client. */
    fun close() {
        val shouldShutdown = synchronized(lock) {
            if (closed) return
            closed = true
            clearSession()
            ownsHttpClient
        }
        if (shouldShutdown) {
            httpClient.dispatcher.executorService.shutdown()
            httpClient.connectionPool.evictAll()
        }
    }

    private fun clearSession() {
        sessionId = null
        protocolVersion = DEFAULT_PROTOCOL_VERSION
        initialized = false
    }

    private fun sendNotification(method: String, params: JsonObject): McpResult<Unit> {
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }
        return when (val result = execute(body, method = method, expectResponse = false, expectedId = null)) {
            is McpResult.Failure -> result
            is McpResult.Success -> McpResult.Success(Unit)
        }
    }

    private fun rpc(method: String, params: JsonObject): McpResult<JsonElement> {
        val id = nextId++
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        return when (val response = execute(body, method = method, expectResponse = true, expectedId = id)) {
            is McpResult.Failure -> response
            is McpResult.Success -> {
                val responseJson = response.value as? JsonObject
                    ?: return McpResult.Failure("REA returned a non-object JSON-RPC response.")
                val error = responseJson["error"] as? JsonObject
                if (error != null) {
                    val message = error["message"]?.let {
                        runCatching { it.jsonPrimitive.contentOrNull }.getOrNull()
                    } ?: "JSON-RPC error"
                    val code = error["code"]?.let {
                        runCatching { it.jsonPrimitive.contentOrNull }.getOrNull()
                    }
                    return McpResult.Failure(
                        "REA error${if (code != null) " ($code)" else ""}: $message",
                    )
                }
                val result = responseJson["result"]
                    ?: return McpResult.Failure("REA response has no result.")
                McpResult.Success(result)
            }
        }
    }

    private fun execute(
        body: JsonObject,
        method: String,
        expectResponse: Boolean,
        expectedId: Int?,
    ): McpResult<JsonElement> {
        val url = loopbackUrlOrNull(endpointUrl)
            ?: return McpResult.Failure(LOOPBACK_ENDPOINT_ERROR)
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .post(body.toString().toRequestBody(JSON_MEDIA))
        sessionId?.let { builder.header("Mcp-Session-Id", it) }
        if (method != "initialize" && (initialized || sessionId != null)) {
            builder.header("MCP-Protocol-Version", protocolVersion)
        }
        return try {
            httpClient.newCall(builder.build()).execute().use { response ->
                val responseSession = response.header("Mcp-Session-Id")
                if (!responseSession.isNullOrBlank()) sessionId = responseSession
                if (!response.isSuccessful) {
                    val text = response.body.string().take(300)
                    if (response.code == 404 && method != "initialize" && (initialized || sessionId != null)) {
                        clearSession()
                        return McpResult.Failure(
                            "REA session expired (HTTP 404); reconnect to start a new MCP session.",
                        )
                    }
                    return McpResult.Failure(
                        "REA HTTP ${response.code}${if (text.isNotBlank()) ": $text" else ""}",
                    )
                }
                if (!expectResponse) return McpResult.Success(JsonNull)
                val responseText = response.body.string()
                val contentType = response.header("Content-Type").orEmpty()
                if (responseText.isBlank()) {
                    return McpResult.Failure("REA returned an empty response.")
                }
                val parsed = parseResponseBody(responseText, contentType, expectedId)
                    ?: return McpResult.Failure("REA returned invalid JSON.")
                McpResult.Success(parsed)
            }
        } catch (error: Exception) {
            McpResult.Failure("REA bridge failed: ${error.message ?: error::class.simpleName}")
        }
    }

    private fun parseResponseBody(
        text: String,
        contentType: String,
        expectedId: Int?,
    ): JsonElement? {
        if (!contentType.contains("text/event-stream", ignoreCase = true)) {
            return runCatching { json.parseToJsonElement(text) }.getOrNull()
        }
        val payloads = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty()) {
                payloads += current.toString()
                current.clear()
            }
        }
        for (line in text.replace("\r\n", "\n").split('\n')) {
            when {
                line.isEmpty() -> flush()
                line.startsWith("data:") -> {
                    val value = line.removePrefix("data:").removePrefix(" ")
                    if (current.isNotEmpty()) current.append('\n')
                    current.append(value)
                }
            }
        }
        flush()
        if (payloads.isEmpty()) {
            return runCatching { json.parseToJsonElement(text.trim()) }.getOrNull()
        }
        val parsed = payloads.mapNotNull { payload ->
            runCatching { json.parseToJsonElement(payload) }.getOrNull()
        }
        if (expectedId != null) {
            parsed.firstOrNull { element ->
                val id = (element as? JsonObject)?.get("id")?.let {
                    runCatching { it.jsonPrimitive.contentOrNull }.getOrNull()
                }
                id == expectedId.toString()
            }?.let { return it }
        }
        return parsed.firstOrNull { element ->
            val obj = element as? JsonObject
            obj != null && (obj.containsKey("result") || obj.containsKey("error"))
        } ?: parsed.firstOrNull()
    }

    private fun loopbackUrlOrNull(raw: String): HttpUrl? {
        val url = raw.trim().toHttpUrlOrNull() ?: return null
        val host = url.host.lowercase().removeSurrounding("[", "]")
        return if (host == "127.0.0.1" || host == "localhost" || host == "::1") url else null
    }

    companion object {
        const val DEFAULT_PROTOCOL_VERSION = "2025-06-18"
        const val LOOPBACK_ENDPOINT_ERROR =
            "REA MCP endpoint must be a loopback URL (127.0.0.1, localhost or ::1)."
        private const val CLIENT_CLOSED_ERROR = "REA client is closed."
        private const val MAX_LIST_PAGES = 50
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

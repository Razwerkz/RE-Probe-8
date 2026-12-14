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
 * Minimal streamable-HTTP MCP client for a PC-hosted REA bridge
 * (`rea mcp --http --port 8765`, reached from the phone via adb forward).
 */
class ReaMcpClient(
    private val endpointUrl: String,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    private var sessionId: String? = null
    private var nextId = 1
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun connect(): McpResult<List<McpTool>> {
        sessionId = null
        nextId = 1
        val init = rpc(
            method = "initialize",
            params = buildJsonObject {
                put("protocolVersion", "2025-06-18")
                putJsonObject("capabilities") {}
                putJsonObject("clientInfo") {
                    put("name", "REProbe8")
                    put("version", "0.1.0")
                }
            },
        )
        if (init is McpResult.Failure) return init
        val notification = sendNotification(
            method = "notifications/initialized",
            params = buildJsonObject {},
        )
        if (notification is McpResult.Failure) return notification
        return listTools()
    }

    fun listTools(): McpResult<List<McpTool>> {
        return when (val result = rpc("tools/list", buildJsonObject {})) {
            is McpResult.Failure -> result
            is McpResult.Success -> {
                val tools = (result.value as? JsonObject)
                    ?.get("tools")
                    ?.jsonArray
                    ?.mapNotNull { element ->
                        val obj = element as? JsonObject ?: return@mapNotNull null
                        val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        McpTool(
                            name = name,
                            description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        )
                    }
                    ?: emptyList()
                McpResult.Success(tools)
            }
        }
    }

    fun callTool(name: String, argumentsJson: String = "{}"): McpResult<String> {
        if (sessionId == null) {
            return McpResult.Failure("REA bridge is not connected; connect first.")
        }
        val arguments = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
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
                val content = (result.value as? JsonObject)
                    ?.get("content")
                    ?.jsonArray
                    ?.mapNotNull { item ->
                        (item as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                    }
                    ?.joinToString("\n")
                McpResult.Success(content?.takeIf { it.isNotBlank() } ?: result.value.toString())
            }
        }
    }

    private fun sendNotification(method: String, params: JsonObject): McpResult<Unit> {
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }
        return when (val result = execute(body, expectResponse = false)) {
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
        return when (val response = execute(body, expectResponse = true)) {
            is McpResult.Failure -> response
            is McpResult.Success -> {
                val responseJson = response.value as? JsonObject
                    ?: return McpResult.Failure("REA returned a non-object JSON-RPC response.")
                val error = responseJson["error"] as? JsonObject
                if (error != null) {
                    val message = error["message"]?.jsonPrimitive?.contentOrNull ?: "JSON-RPC error"
                    val code = error["code"]?.jsonPrimitive?.contentOrNull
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

    private fun execute(body: JsonObject, expectResponse: Boolean): McpResult<JsonElement> {
        val url = endpointUrl.trim().toHttpUrlOrNull()
            ?: return McpResult.Failure("Invalid REA MCP URL.")
        val method = body["method"]?.jsonPrimitive?.contentOrNull
        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .post(body.toString().toRequestBody(JSON_MEDIA))
        sessionId?.let { builder.header("Mcp-Session-Id", it) }
        if (sessionId != null && method != "initialize") {
            builder.header("MCP-Protocol-Version", "2025-06-18")
        }
        return try {
            httpClient.newCall(builder.build()).execute().use { response ->
                val responseSession = response.header("Mcp-Session-Id")
                if (!responseSession.isNullOrBlank()) sessionId = responseSession
                if (!response.isSuccessful) {
                    val text = response.body.string().take(200)
                    return McpResult.Failure(
                        "REA HTTP ${response.code}${if (text.isNotBlank()) ": $text" else ""}",
                    )
                }
                if (!expectResponse) return McpResult.Success(JsonNull)
                val responseText = response.body.string()
                val contentType = response.header("Content-Type").orEmpty()
                val payload = if (contentType.contains("text/event-stream")) {
                    extractSseJson(responseText)
                } else {
                    responseText
                }
                if (payload.isBlank()) return McpResult.Failure("REA returned an empty response.")
                val parsed = runCatching { json.parseToJsonElement(payload) }.getOrNull()
                    ?: return McpResult.Failure("REA returned invalid JSON.")
                McpResult.Success(parsed)
            }
        } catch (error: Exception) {
            McpResult.Failure("REA bridge failed: ${error.message ?: error::class.simpleName}")
        }
    }

    private fun extractSseJson(text: String): String {
        val dataLines = text
            .replace("\r\n", "\n")
            .split('\n')
            .filter { it.startsWith("data:") }
            .map { it.removePrefix("data:").trimStart() }
        return dataLines.firstOrNull { it.trim().startsWith("{") } ?: dataLines.joinToString("\n")
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

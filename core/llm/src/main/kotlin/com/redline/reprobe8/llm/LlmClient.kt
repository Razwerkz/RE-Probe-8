package com.redline.reprobe8.llm

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources

/** Boundary used by UI/view models so they can be tested with a fake client. */
interface LlmClientApi {
    val providerInfo: LlmProviderInfo get() = LOCAL_LLM_PROVIDER_INFO
    fun providerInfoFlow(): Flow<LlmProviderInfo> = flowOf(providerInfo)
    fun healthFlow(pollIntervalMs: Long = HEALTH_POLL_INTERVAL_MS): Flow<ServerStatus>
    suspend fun checkHealth(): ServerStatus
    suspend fun fetchModels(): List<LlmModel>
    fun streamChat(request: ChatRequest): Flow<ChatStreamEvent>
    fun close() {}
}

/**
 * OkHttp client for the on-device llama.cpp server.
 *
 * The app never starts/stops Termux or reads GGUF files; it only talks to the
 * local HTTP API. Long read timeout (300s) covers cold model loads/switches.
 */
class LlmClient(
    private val baseUrlProvider: () -> String,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LlmClientApi {

    constructor(
        baseUrl: String,
        httpClient: OkHttpClient = defaultHttpClient(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this({ baseUrl }, httpClient, ioDispatcher)

    private val probeClient: OkHttpClient by lazy {
        httpClient.newBuilder().callTimeout(PROBE_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    }

    override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = flow {
        while (currentCoroutineContext().isActive) {
            emit(checkHealth())
            delay(pollIntervalMs)
        }
    }

    override suspend fun checkHealth(): ServerStatus = withContext(ioDispatcher) {
        val online = runCatching {
            val request = Request.Builder().url(rootUrl("health")).get().build()
            probeClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use false
                val body = response.body.string().orEmpty()
                val status = runCatching {
                    json.parseToJsonElement(body).jsonObject["status"]?.jsonPrimitive?.content
                }.getOrNull()
                status.equals("ok", ignoreCase = true)
            }
        }.getOrDefault(false)
        if (online) ServerStatus.ONLINE else ServerStatus.OFFLINE
    }

    override suspend fun fetchModels(): List<LlmModel> = withContext(ioDispatcher) {
        val remoteIds = runCatching { fetchOpenAiModelIds() }.getOrNull()
        val ids = remoteIds
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }
            ?: FALLBACK_MODELS.map { it.id }
        val statuses = runCatching { fetchModelStatuses() }.getOrDefault(emptyMap())
        ids.map { id ->
            val status = statuses[id]
                ?: statuses.entries.firstOrNull { (key, _) ->
                    normalizedModelKey(key) == normalizedModelKey(id)
                }?.value
                ?: ModelLoadStatus.UNKNOWN
            LlmModel(
                id = id,
                contextLimit = ContextTrimmer.contextLimitFor(id),
                status = status,
            )
        }
    }

    private fun normalizedModelKey(value: String): String =
        value.substringAfterLast('/').removeSuffix(".gguf")

    override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = callbackFlow {
        val payload = requestJson.encodeToString(
            ChatCompletionRequest(
                model = request.model,
                messages = request.messages.map { message ->
                    WireMessage(
                        role = message.role,
                        content = message.content,
                        toolCalls = message.toolCalls.takeIf { it.isNotEmpty() },
                        toolCallId = message.toolCallId,
                    )
                },
                maxTokens = request.maxTokens,
                stream = true,
                temperature = request.temperature,
                tools = request.tools.takeIf { it.isNotEmpty() },
            ),
        )
        val httpRequest = Request.Builder()
            .url(apiUrl("chat/completions"))
            .header("Accept", "text/event-stream")
            .header("Authorization", "Bearer local")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val reasoning = StringBuilder()
        val content = StringBuilder()
        var finishReason: String? = null
        var completed = false
        val toolCallBuilders = sortedMapOf<Int, ToolCallBuilder>()

        fun complete() {
            if (completed) return
            completed = true
            val contentStr = content.toString()
            val reasoningStr = reasoning.toString()
            val calls = toolCallBuilders.map { (index, builder) ->
                LlmToolCall(
                    id = builder.id.ifBlank { "call_$index" },
                    function = LlmFunctionCall(
                        name = builder.name,
                        arguments = builder.arguments.toString(),
                    ),
                )
            }
            val truncated = contentStr.isEmpty() && reasoningStr.isNotEmpty() && calls.isEmpty()
            trySend(
                ChatStreamEvent.Completed(
                    finishReason = finishReason,
                    contentChars = contentStr.length,
                    reasoningChars = reasoningStr.length,
                    truncated = truncated,
                    suggestedMaxTokens = if (truncated) DEFAULT_MAX_TOKENS else null,
                    toolCalls = calls,
                ),
            )
            close()
        }

        val listener = object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                if (completed) return
                val trimmed = data.trim()
                if (trimmed.isEmpty()) return
                if (trimmed == "[DONE]") {
                    complete()
                    return
                }
                val chunk = try {
                    json.decodeFromString<ChatCompletionChunk>(trimmed)
                } catch (e: Exception) {
                    completed = true
                    close(IOException("Malformed SSE chunk from LLM server", e))
                    return
                }
                val choice = chunk.choices.firstOrNull() ?: return
                val toolCallDeltas = choice.delta?.toolCalls ?: choice.message?.toolCalls
                toolCallDeltas?.forEachIndexed { position, toolCall ->
                    val index = toolCall.index ?: position
                    val builder = toolCallBuilders.getOrPut(index) { ToolCallBuilder() }
                    if (!toolCall.id.isNullOrBlank()) builder.id = toolCall.id
                    val function = toolCall.function
                    val functionName = function?.name
                    val functionArguments = function?.arguments
                    if (!functionName.isNullOrBlank()) builder.name += functionName
                    if (!functionArguments.isNullOrEmpty()) {
                        builder.arguments.append(functionArguments)
                    }
                    trySend(
                        ChatStreamEvent.ToolCallDelta(
                            index = index,
                            id = toolCall.id,
                            name = functionName,
                            argumentsDelta = functionArguments,
                        ),
                    )
                }
                val reasoningDelta = choice.delta?.reasoningContent ?: choice.message?.reasoningContent
                if (!reasoningDelta.isNullOrEmpty()) {
                    reasoning.append(reasoningDelta)
                    trySend(ChatStreamEvent.ReasoningDelta(reasoningDelta))
                }
                val contentDelta = choice.delta?.content ?: choice.message?.content
                if (!contentDelta.isNullOrEmpty()) {
                    content.append(contentDelta)
                    trySend(ChatStreamEvent.ContentDelta(contentDelta))
                }
                if (choice.finishReason != null) {
                    finishReason = choice.finishReason
                    // finish_reason is terminal in OpenAI-compatible SSE; complete even if
                    // the server omits [DONE] and keeps the connection open.
                    complete()
                }
            }

            override fun onClosed(eventSource: EventSource) {
                complete()
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                if (completed) return
                completed = true
                val detail = response?.let { resp ->
                    runCatching { resp.body.string() }.getOrNull()
                }?.takeIf { it.isNotBlank() }
                val message = buildString {
                    append("LLM stream failed")
                    response?.code?.let { append(": HTTP ").append(it) }
                    detail?.let { append(" - ").append(it.take(300)) }
                    t?.let { append(" (").append(it.message ?: it::class.simpleName).append(")") }
                }
                close(IOException(message, t))
            }
        }

        val eventSource = EventSources.createFactory(httpClient).newEventSource(httpRequest, listener)
        awaitClose { eventSource.cancel() }
    }

    override fun close() {
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }

    private fun baseUrl(): HttpUrl = baseUrlProvider().trim().trimEnd('/').toHttpUrl()

    private fun apiUrl(path: String): HttpUrl =
        baseUrl().newBuilder().addPathSegments(path.trimStart('/')).build()

    private fun rootUrl(path: String): HttpUrl =
        baseUrl().resolve("/" + path.trimStart('/')) ?: error("Invalid LLM root path: $path")

    private fun fetchOpenAiModelIds(): List<String> {
        val request = Request.Builder().url(apiUrl("models")).get().build()
        probeClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val root = json.parseToJsonElement(response.body.string().orEmpty()).jsonObject
            val array = (root["data"] as? JsonArray) ?: (root["models"] as? JsonArray) ?: return emptyList()
            return array.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                (obj["id"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["model"] as? JsonPrimitive)?.contentOrNull
            }
        }
    }

    private fun fetchModelStatuses(): Map<String, ModelLoadStatus> {
        val request = Request.Builder().url(rootUrl("models")).get().build()
        probeClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val root = json.parseToJsonElement(response.body.string().orEmpty()).jsonObject
            val array = (root["data"] as? JsonArray) ?: (root["models"] as? JsonArray) ?: return emptyMap()
            val result = LinkedHashMap<String, ModelLoadStatus>()
            for (element in array) {
                val obj = element as? JsonObject ?: continue
                val id = (obj["id"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["name"] as? JsonPrimitive)?.contentOrNull
                    ?: (obj["model"] as? JsonPrimitive)?.contentOrNull
                    ?: continue
                val statusElement = obj["status"]
                val statusString = when (statusElement) {
                    is JsonObject -> {
                        when (val value = statusElement["value"]) {
                            is JsonPrimitive -> value.contentOrNull
                            is JsonObject -> (value["value"] as? JsonPrimitive)?.contentOrNull
                            else -> null
                        }
                    }
                    is JsonPrimitive -> statusElement.contentOrNull
                    else -> null
                }
                result[id] = parseLoadStatus(statusString)
            }
            return result
        }
    }

    private fun parseLoadStatus(value: String?): ModelLoadStatus = when (value?.trim()?.lowercase()) {
        "loaded" -> ModelLoadStatus.LOADED
        "sleeping" -> ModelLoadStatus.SLEEPING
        "unloaded" -> ModelLoadStatus.UNLOADED
        else -> ModelLoadStatus.UNKNOWN
    }

    private class ToolCallBuilder {
        var id: String = ""
        var name: String = ""
        val arguments: StringBuilder = StringBuilder()
    }

    @Serializable
    private data class WireMessage(
        val role: String,
        val content: String,
        @SerialName("tool_calls") val toolCalls: List<LlmToolCall>? = null,
        @SerialName("tool_call_id") val toolCallId: String? = null,
    )

    @Serializable
    private data class ChatCompletionRequest(
        val model: String,
        val messages: List<WireMessage>,
        @SerialName("max_tokens") val maxTokens: Int,
        val stream: Boolean = true,
        val temperature: Double? = null,
        val tools: List<LlmToolSpec>? = null,
    )

    @Serializable
    private data class ChatCompletionChunk(
        val choices: List<ChunkChoice> = emptyList(),
    )

    @Serializable
    private data class ChunkChoice(
        val delta: ChunkPayload? = null,
        val message: ChunkPayload? = null,
        @SerialName("finish_reason") val finishReason: String? = null,
    )

    @Serializable
    private data class ChunkPayload(
        val role: String? = null,
        val content: String? = null,
        @SerialName("reasoning_content") val reasoningContent: String? = null,
        @SerialName("tool_calls") val toolCalls: List<ChunkToolCall>? = null,
    )

    @Serializable
    private data class ChunkToolCall(
        val index: Int? = null,
        val id: String? = null,
        val type: String? = null,
        val function: ChunkFunction? = null,
    )

    @Serializable
    private data class ChunkFunction(
        val name: String? = null,
        val arguments: String? = null,
    )

    companion object {
        const val CONNECT_TIMEOUT_SECONDS = 15L
        const val READ_TIMEOUT_SECONDS = 300L
        const val WRITE_TIMEOUT_SECONDS = 30L
        private const val PROBE_CALL_TIMEOUT_SECONDS = 5L

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            coerceInputValues = true
        }

        private val requestJson = Json {
            encodeDefaults = true
            explicitNulls = false
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }
}

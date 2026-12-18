package com.redline.reprobe8.nano

import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.ContextTrimmer
import com.redline.reprobe8.llm.DEFAULT_MAX_TOKENS
import com.redline.reprobe8.llm.GEMINI_NANO_MODEL_ID
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmFunctionCall
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.LlmToolCall
import com.redline.reprobe8.llm.ModelLoadStatus
import com.redline.reprobe8.llm.ServerStatus
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

class NanoLlmClient(
    private val backend: NanoBackend,
    private val manager: NanoModelManager,
) : LlmClientApi {
    override val providerInfo: LlmProviderInfo
        get() = providerInfoFor(manager.state.value)

    override fun providerInfoFlow(): Flow<LlmProviderInfo> =
        manager.state.map { providerInfoFor(it) }.distinctUntilChanged()

    private fun providerInfoFor(state: NanoModelState): LlmProviderInfo = LlmProviderInfo(
        id = "gemini-nano",
        label = "Gemini Nano (AICore)",
        activeModelId = GEMINI_NANO_MODEL_ID,
        contextLimitTokens = state.tokenLimit,
        toolCallingSupported = state.isAvailable && state.toolCallingSupported,
        availability = when {
            state.downloading -> LlmProviderAvailability.DOWNLOADING
            state.status == NanoFeatureStatus.AVAILABLE -> LlmProviderAvailability.AVAILABLE
            state.status == NanoFeatureStatus.DOWNLOADABLE -> LlmProviderAvailability.DOWNLOADABLE
            state.status == NanoFeatureStatus.DOWNLOADING -> LlmProviderAvailability.DOWNLOADING
            else -> LlmProviderAvailability.UNAVAILABLE
        },
    )

    override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> =
        manager.state.map { state ->
            if (state.isAvailable) ServerStatus.ONLINE else ServerStatus.OFFLINE
        }

    override suspend fun checkHealth(): ServerStatus {
        manager.refresh()
        return if (manager.state.value.isAvailable) ServerStatus.ONLINE else ServerStatus.OFFLINE
    }

    override suspend fun fetchModels(): List<LlmModel> {
        if (manager.state.value.capabilities == null) manager.refresh()
        val state = manager.state.value
        val capabilities = state.capabilities
        return listOf(
            LlmModel(
                id = GEMINI_NANO_MODEL_ID,
                contextLimit = capabilities?.tokenLimit ?: ContextTrimmer.CONTEXT_4K,
                status = if (capabilities?.status == NanoFeatureStatus.AVAILABLE) {
                    ModelLoadStatus.LOADED
                } else {
                    ModelLoadStatus.UNLOADED
                },
                displayName = "Gemini Nano (AICore)",
            ),
        )
    }

    override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = flow {
        var state = manager.state.value
        if (state.capabilities == null || state.status != NanoFeatureStatus.AVAILABLE) {
            state = manager.refresh()
        }
        val capabilities = state.capabilities
        if (capabilities == null || capabilities.status != NanoFeatureStatus.AVAILABLE) {
            val status = capabilities?.status ?: NanoFeatureStatus.UNAVAILABLE
            throw IOException(
                "Gemini Nano is not available ($status); open Settings → Gemini Nano (AICore) to download or update it.",
            )
        }
        if (request.tools.isNotEmpty() && !capabilities.functionCalling) {
            throw IOException(
                "Gemini Nano function calling is not available on this device; switch provider to Auto or Local server in Settings → Gemini Nano (AICore).",
            )
        }

        val baseRequest = NanoChatMapper.toGenerateRequest(
            request = request,
            enableThinking = request.tools.isNotEmpty() && capabilities.thinking,
        )
        val inputTokens = try {
            backend.countTokens(capabilities.config, baseRequest)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            throw IOException(NanoErrorMapper.userMessage(error))
        }
        val remaining = capabilities.tokenLimit - inputTokens
        if (remaining <= 0) {
            throw IOException(
                "Gemini Nano context limit exceeded ($inputTokens/${capabilities.tokenLimit} tokens).",
            )
        }
        val cappedRequest = baseRequest.copy(
            maxOutputTokens = request.maxTokens.coerceIn(1, minOf(remaining, capabilities.tokenLimit)),
        )

        val toolCalls = mutableListOf<LlmToolCall>()
        var contentChars = 0
        var reasoningChars = 0
        var toolIndex = 0

        try {
            backend.generate(capabilities.config, cappedRequest).collect { event ->
                when (event) {
                    is NanoStreamEvent.ThoughtDelta -> {
                        reasoningChars += event.text.length
                        emit(ChatStreamEvent.ReasoningDelta(event.text))
                    }

                    is NanoStreamEvent.TextDelta -> {
                        contentChars += event.text.length
                        emit(ChatStreamEvent.ContentDelta(event.text))
                    }

                    is NanoStreamEvent.ToolCalls -> {
                        event.calls.forEach { call ->
                            val id = call.id?.takeIf { it.isNotBlank() } ?: "call_${toolIndex}"
                            val arguments = call.argumentsJson.ifBlank { "{}" }
                            val index = toolIndex++
                            emit(
                                ChatStreamEvent.ToolCallDelta(
                                    index = index,
                                    id = id,
                                    name = call.name,
                                    argumentsDelta = arguments,
                                ),
                            )
                            toolCalls += LlmToolCall(
                                id = id,
                                function = LlmFunctionCall(name = call.name, arguments = arguments),
                            )
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            throw IOException(NanoErrorMapper.userMessage(error))
        }

        val truncated = contentChars == 0 && reasoningChars > 0 && toolCalls.isEmpty()
        emit(
            ChatStreamEvent.Completed(
                finishReason = if (toolCalls.isNotEmpty()) "tool_calls" else "stop",
                contentChars = contentChars,
                reasoningChars = reasoningChars,
                truncated = truncated,
                suggestedMaxTokens = if (truncated) DEFAULT_MAX_TOKENS else null,
                toolCalls = toolCalls.toList(),
            ),
        )
    }
}

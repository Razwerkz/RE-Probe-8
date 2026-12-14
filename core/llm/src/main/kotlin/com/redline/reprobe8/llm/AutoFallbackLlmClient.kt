package com.redline.reprobe8.llm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Auto-mode client: stream from [primary] (Gemini Nano), but if it fails before
 * emitting any event, retry the request on [fallback] (llama.cpp) with
 * [fallbackModelId]. Once primary has emitted output, errors propagate so
 * partial answers from two providers are never mixed.
 */
class AutoFallbackLlmClient(
    private val primary: LlmClientApi,
    private val fallback: LlmClientApi,
    private val fallbackModelId: String = LOCAL_TOOL_MODEL_ID,
) : LlmClientApi {
    override val providerInfo: LlmProviderInfo get() = primary.providerInfo

    override fun providerInfoFlow(): Flow<LlmProviderInfo> = primary.providerInfoFlow()

    override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = primary.healthFlow(pollIntervalMs)

    override suspend fun checkHealth(): ServerStatus = primary.checkHealth()

    override suspend fun fetchModels(): List<LlmModel> = primary.fetchModels()

    override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = flow {
        var emitted = false
        try {
            primary.streamChat(request).collect { event ->
                emitted = true
                emit(event)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (emitted) throw error
            fallback.streamChat(request.copy(model = fallbackModelId)).collect { event ->
                emit(event)
            }
        }
    }
}

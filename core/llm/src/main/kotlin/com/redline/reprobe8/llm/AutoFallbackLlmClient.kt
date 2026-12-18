package com.redline.reprobe8.llm

import java.io.IOException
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
        var announcedPrimary = false

        fun selected(client: LlmClientApi, modelId: String, fallbackUsed: Boolean): ChatStreamEvent.ProviderSelected {
            val info = client.providerInfo
            return ChatStreamEvent.ProviderSelected(
                providerId = info.id,
                providerLabel = info.label,
                modelId = modelId,
                fallbackUsed = fallbackUsed,
            )
        }

        try {
            primary.streamChat(request).collect { event ->
                if (!announcedPrimary) {
                    announcedPrimary = true
                    emitted = true
                    emit(selected(primary, request.model, fallbackUsed = false))
                }
                emit(event)
            }
            if (!announcedPrimary) {
                emit(selected(primary, request.model, fallbackUsed = false))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (primaryError: Throwable) {
            if (emitted) throw primaryError
            try {
                var announcedFallback = false
                val fallbackBudgetTokens = (
                    ContextTrimmer.contextLimitFor(fallbackModelId) -
                        maxOf(ContextTrimmer.SAFETY_MARGIN_TOKENS, request.maxTokens)
                    ).coerceAtLeast(1)
                val fallbackRequest = request.copy(
                    model = fallbackModelId,
                    messages = ContextTrimmer.trim(
                        request.messages,
                        fallbackModelId,
                        budgetTokens = fallbackBudgetTokens,
                    ),
                )
                fallback.streamChat(fallbackRequest).collect { event ->
                    if (!announcedFallback) {
                        announcedFallback = true
                        emit(selected(fallback, fallbackModelId, fallbackUsed = true))
                    }
                    emit(event)
                }
                if (!announcedFallback) {
                    emit(selected(fallback, fallbackModelId, fallbackUsed = true))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (fallbackError: Throwable) {
                val primaryReason = primaryError.message ?: primaryError::class.simpleName ?: "unknown error"
                val fallbackReason = fallbackError.message ?: fallbackError::class.simpleName ?: "unknown error"
                throw IOException(
                    "${primary.providerInfo.label} failed: $primaryReason; " +
                        "${fallback.providerInfo.label} fallback failed: $fallbackReason",
                    fallbackError,
                )
            }
        }
    }
}

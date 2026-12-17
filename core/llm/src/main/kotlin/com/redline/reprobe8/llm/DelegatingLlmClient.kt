package com.redline.reprobe8.llm

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest

/**
 * Stable [LlmClientApi] holder for the app shell. The current provider client
 * can change (AICore availability polls, provider mode switches) without
 * recreating plugins or view models: flows follow the active delegate and each
 * stream captures the delegate that was active when it started.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DelegatingLlmClient(initial: LlmClientApi) : LlmClientApi {
    private val delegate = MutableStateFlow(initial)

    fun update(client: LlmClientApi) {
        if (delegate.value !== client) delegate.value = client
    }

    override val providerInfo: LlmProviderInfo
        get() = delegate.value.providerInfo

    override fun providerInfoFlow(): Flow<LlmProviderInfo> =
        delegate.flatMapLatest { it.providerInfoFlow() }.distinctUntilChanged()

    override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> =
        delegate.flatMapLatest { it.healthFlow(pollIntervalMs) }.distinctUntilChanged()

    override suspend fun checkHealth(): ServerStatus = delegate.value.checkHealth()

    override suspend fun fetchModels(): List<LlmModel> = delegate.value.fetchModels()

    override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> {
        val target = delegate.value
        return target.streamChat(request)
    }

    override fun close() {
        delegate.value.close()
    }
}

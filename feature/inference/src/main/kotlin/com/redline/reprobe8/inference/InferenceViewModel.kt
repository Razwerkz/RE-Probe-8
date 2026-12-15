package com.redline.reprobe8.inference

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.ContextTrimmer
import com.redline.reprobe8.llm.DEFAULT_MAX_TOKENS
import com.redline.reprobe8.llm.FALLBACK_MODELS
import com.redline.reprobe8.llm.GEMINI_NANO_MODEL_ID
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.isGeminiNano
import com.redline.reprobe8.llm.isBelowRecommendedTokenFloor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

const val INFERENCE_SYSTEM_PROMPT =
    "You are RE Probe 8's on-device diagnostic assistant. Answer concisely and technically."

val MAX_TOKEN_OPTIONS: List<Int> = listOf(64, 512, 1024, 2048)

enum class ChatRole { USER, ASSISTANT }

data class ChatUiMessage(
    val id: Long,
    val role: ChatRole,
    val content: String = "",
    val reasoning: String = "",
    val truncated: Boolean = false,
    val suggestedMaxTokens: Int? = null,
    val stopped: Boolean = false,
    val error: String? = null,
)

data class InferenceUiState(
    val models: List<LlmModel> = FALLBACK_MODELS,
    val selectedModelId: String = FALLBACK_MODELS.first().id,
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    val input: String = "",
    val messages: List<ChatUiMessage> = emptyList(),
    val isStreaming: Boolean = false,
    val loadingModelId: String? = null,
    val isRefreshingModels: Boolean = false,
) {
    val selectedModel: LlmModel
        get() = models.firstOrNull { it.id == selectedModelId } ?: LlmModel(selectedModelId)

    val showTokenFloorWarning: Boolean
        get() = isBelowRecommendedTokenFloor(maxTokens)

    val estimatedContextTokens: Int
        get() = ContextTrimmer.estimateTokens(chatHistoryForEstimate())

    val contextUsageLabel: String
        get() = "$estimatedContextTokens / ${selectedModel.contextLabel}"

    val contextUsageFraction: Float
        get() = (estimatedContextTokens.toFloat() / selectedModel.contextLimit.toFloat()).coerceIn(0f, 1f)

    private fun chatHistoryForEstimate(): List<ChatMessage> = buildList {
        add(ChatMessage.system(INFERENCE_SYSTEM_PROMPT))
        messages.forEach { message ->
            if (message.content.isNotEmpty()) {
                add(
                    ChatMessage(
                        role = message.role.asChatRole(),
                        content = message.content,
                    ),
                )
            }
        }
    }
}

private fun ChatRole.asChatRole(): String = when (this) {
    ChatRole.USER -> ChatMessage.ROLE_USER
    ChatRole.ASSISTANT -> ChatMessage.ROLE_ASSISTANT
}

private fun defaultModelsFor(providerInfo: LlmProviderInfo): List<LlmModel> =
    if (providerInfo.isGeminiNano) {
        listOf(
            LlmModel(
                id = GEMINI_NANO_MODEL_ID,
                contextLimit = providerInfo.contextLimitTokens.coerceAtLeast(1),
                displayName = providerInfo.label,
            ),
        )
    } else {
        FALLBACK_MODELS
    }

class InferenceViewModel(private val client: LlmClientApi) : ViewModel() {

    private val defaultModels: List<LlmModel> = defaultModelsFor(client.providerInfo)
    private val _uiState = MutableStateFlow(
        InferenceUiState(
            models = defaultModels,
            selectedModelId = defaultModels.first().id,
        ),
    )
    val uiState: StateFlow<InferenceUiState> = _uiState.asStateFlow()

    private var nextMessageId: Long = 1L
    private var streamJob: Job? = null
    private var activeAssistantId: Long? = null

    init {
        refreshModels()
    }

    fun refreshModels() {
        if (_uiState.value.isRefreshingModels) return
        _uiState.update { it.copy(isRefreshingModels = true) }
        viewModelScope.launch {
            val fetched = runCatching { client.fetchModels() }.getOrNull()
            val resolved = fetched?.takeIf { it.isNotEmpty() } ?: defaultModels
            _uiState.update { state ->
                val selection = state.selectedModelId
                    .takeIf { id -> resolved.any { it.id == id } }
                    ?: resolved.first().id
                state.copy(
                    models = resolved,
                    selectedModelId = selection,
                    isRefreshingModels = false,
                )
            }
        }
    }

    fun selectModel(modelId: String) {
        _uiState.update { state ->
            if (state.models.any { it.id == modelId }) state.copy(selectedModelId = modelId) else state
        }
    }

    fun selectMaxTokens(maxTokens: Int) {
        if (maxTokens <= 0) return
        _uiState.update { it.copy(maxTokens = maxTokens) }
    }

    fun updateInput(text: String) {
        _uiState.update { it.copy(input = text) }
    }

    fun sendMessage() {
        sendCurrentInput()
    }

    fun sendMessage(text: String) {
        updateInput(text)
        sendCurrentInput()
    }

    /** Cancels the in-flight prompt, keeping any partial response on screen. */
    fun stopGeneration() {
        if (!_uiState.value.isStreaming) return
        val assistantId = activeAssistantId
        activeAssistantId = null
        streamJob?.cancel()
        streamJob = null
        _uiState.update { state ->
            state.copy(
                isStreaming = false,
                loadingModelId = null,
                messages = state.messages.map { message ->
                    if (message.id == assistantId && message.role == ChatRole.ASSISTANT) {
                        message.copy(stopped = true)
                    } else {
                        message
                    }
                },
            )
        }
        refreshModels()
    }

    /** Starts a fresh conversation, cancelling generation and clearing context. */
    fun newSession() {
        activeAssistantId = null
        streamJob?.cancel()
        streamJob = null
        _uiState.update { state ->
            state.copy(
                input = "",
                messages = emptyList(),
                isStreaming = false,
                loadingModelId = null,
            )
        }
    }

    /** Entry point for `onSendToInference` payloads from other workbench modes. */
    fun consumeInitialPrompt(prompt: String) {
        if (prompt.isBlank()) return
        if (_uiState.value.isStreaming) {
            _uiState.update { it.copy(input = prompt) }
            return
        }
        _uiState.update { it.copy(input = prompt) }
        sendCurrentInput()
    }

    /**
     * Drops the truncated reasoning-only assistant turn and re-issues the same
     * last user message at [retryMaxTokens] (defaults to the 1024-token floor).
     */
    fun retryTruncated(retryMaxTokens: Int = DEFAULT_MAX_TOKENS) {
        val state = _uiState.value
        if (state.isStreaming) return
        val lastMessage = state.messages.lastOrNull() ?: return
        if (lastMessage.role != ChatRole.ASSISTANT || !lastMessage.truncated) return
        val withoutTruncated = state.messages.dropLast(1)
        if (withoutTruncated.lastOrNull { it.role == ChatRole.USER } == null) return

        val assistantId = nextMessageId++
        val placeholder = ChatUiMessage(id = assistantId, role = ChatRole.ASSISTANT)
        _uiState.update {
            it.copy(
                maxTokens = retryMaxTokens,
                messages = withoutTruncated + placeholder,
                isStreaming = true,
                loadingModelId = it.selectedModelId,
            )
        }
        startStream(assistantId)
    }

    private fun sendCurrentInput() {
        val state = _uiState.value
        if (state.isStreaming) return
        val text = state.input.trim()
        if (text.isEmpty()) return

        val userMessage = ChatUiMessage(id = nextMessageId++, role = ChatRole.USER, content = text)
        val assistantId = nextMessageId++
        val assistantMessage = ChatUiMessage(id = assistantId, role = ChatRole.ASSISTANT)
        _uiState.update {
            it.copy(
                input = "",
                messages = it.messages + userMessage + assistantMessage,
                isStreaming = true,
                loadingModelId = it.selectedModelId,
            )
        }
        startStream(assistantId)
    }

    private fun startStream(assistantId: Long) {
        val snapshot = _uiState.value
        val model = snapshot.selectedModel
        val history = buildList {
            add(ChatMessage.system(INFERENCE_SYSTEM_PROMPT))
            snapshot.messages.forEach { message ->
                if (message.id == assistantId) return@forEach
                if (message.content.isEmpty()) return@forEach
                if (message.role == ChatRole.ASSISTANT && message.error != null) return@forEach
                add(
                    ChatMessage(
                        role = message.role.asChatRole(),
                        content = message.content,
                    ),
                )
            }
        }
        val trimmed = ContextTrimmer.trim(
            history,
            model.id,
            budgetTokens = (model.contextLimit - ContextTrimmer.SAFETY_MARGIN_TOKENS).coerceAtLeast(1),
        )
        val request = ChatRequest(
            model = model.id,
            messages = trimmed,
            maxTokens = snapshot.maxTokens,
        )

        activeAssistantId = assistantId
        var refreshedForLoad = false
        fun refreshModelStatusOnce() {
            if (!refreshedForLoad) {
                refreshedForLoad = true
                refreshModels()
            }
        }
        streamJob = viewModelScope.launch {
            try {
                client.streamChat(request).collect { event ->
                    if (activeAssistantId != assistantId) return@collect
                    when (event) {
                        is ChatStreamEvent.ToolCallDelta -> refreshModelStatusOnce()

                        is ChatStreamEvent.ReasoningDelta -> {
                            refreshModelStatusOnce()
                            updateAssistant(assistantId) { message ->
                                message.copy(reasoning = message.reasoning + event.text)
                            }
                        }

                        is ChatStreamEvent.ContentDelta -> {
                            refreshModelStatusOnce()
                            updateAssistant(assistantId) { message ->
                                message.copy(content = message.content + event.text)
                            }
                        }

                        is ChatStreamEvent.Completed -> {
                            activeAssistantId = null
                            refreshModels()
                            _uiState.update { state ->
                                state.copy(
                                    isStreaming = false,
                                    loadingModelId = null,
                                    messages = state.messages.map { message ->
                                        if (message.id == assistantId) {
                                            message.copy(
                                                truncated = event.truncated,
                                                suggestedMaxTokens = event.suggestedMaxTokens,
                                            )
                                        } else {
                                            message
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                if (activeAssistantId == assistantId) {
                    activeAssistantId = null
                    refreshModels()
                    _uiState.update { state ->
                        if (state.isStreaming) state.copy(isStreaming = false, loadingModelId = null) else state
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (activeAssistantId == assistantId) {
                    activeAssistantId = null
                    refreshModels()
                    _uiState.update { state ->
                        state.copy(
                            isStreaming = false,
                            loadingModelId = null,
                            messages = state.messages.map { message ->
                                if (message.id == assistantId) {
                                    message.copy(
                                        error = error.message ?: error::class.simpleName ?: "Request failed",
                                    )
                                } else {
                                    message
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    private fun updateAssistant(id: Long, transform: (ChatUiMessage) -> ChatUiMessage) {
        _uiState.update { state ->
            state.copy(
                loadingModelId = null,
                messages = state.messages.map { message ->
                    if (message.id == id) transform(message) else message
                },
            )
        }
    }

    companion object {
        fun factory(client: LlmClientApi): ViewModelProvider.Factory = viewModelFactory {
            initializer { InferenceViewModel(client) }
        }
    }
}

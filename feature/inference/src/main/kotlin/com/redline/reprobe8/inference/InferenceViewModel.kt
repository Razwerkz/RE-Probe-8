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
import com.redline.reprobe8.llm.LOCAL_LLM_PROVIDER_INFO
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.ModelLoadStatus
import com.redline.reprobe8.llm.isGeminiNano
import com.redline.reprobe8.llm.isBelowRecommendedTokenFloor
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    val providerLabel: String? = null,
    val actualModelId: String? = null,
    val fallbackUsed: Boolean = false,
    val sourceLabel: String? = null,
    val attachmentName: String? = null,
    val stats: GenerationStats? = null,
)

data class InferenceUiState(
    val models: List<LlmModel> = FALLBACK_MODELS,
    val selectedModelId: String = FALLBACK_MODELS.first().id,
    val maxTokens: Int = DEFAULT_MAX_TOKENS,
    val input: String = "",
    val pendingAttachment: AttachedText? = null,
    val attachmentError: String? = null,
    val messages: List<ChatUiMessage> = emptyList(),
    val isStreaming: Boolean = false,
    val loadingModelId: String? = null,
    val isRefreshingModels: Boolean = false,
    val providerInfo: LlmProviderInfo = LOCAL_LLM_PROVIDER_INFO,
    val systemPromptPresetId: String = DEFAULT_SYSTEM_PROMPT_PRESET_ID,
    val customSystemPrompt: String = "",
    val showReasoningByDefault: Boolean = true,
    val reasoningExpandedById: Map<Long, Boolean> = emptyMap(),
    val pinnedMessageIds: Set<Long> = emptySet(),
    val excludedMessageIds: Set<Long> = emptySet(),
    val currentSourceLabel: String? = null,
    val pendingSourceLabel: String? = null,
    val sessionHistory: List<InferenceSessionSummary> = emptyList(),
    val currentSessionId: String? = null,
    val currentSessionTitle: String = "New session",
    val historyNotice: String? = null,
) {
    val selectedModel: LlmModel
        get() = models.firstOrNull { it.id == selectedModelId } ?: LlmModel(selectedModelId)

    val effectiveSystemPrompt: String
        get() = resolveSystemPrompt(systemPromptPresetId, customSystemPrompt)

    val showTokenFloorWarning: Boolean
        get() = isBelowRecommendedTokenFloor(maxTokens)

    val estimatedContextTokens: Int by lazy {
        ContextTrimmer.estimateTokens(
            prepareRequestHistory(
                uiMessages = messages,
                systemPrompt = effectiveSystemPrompt,
                pinnedMessageIds = pinnedMessageIds,
                excludedMessageIds = excludedMessageIds,
            ).messages,
        )
    }

    val contextUsageLabel: String
        get() = "$estimatedContextTokens / ${selectedModel.contextLabel}"

    val contextUsageFraction: Float
        get() = (estimatedContextTokens.toFloat() / selectedModel.contextLimit.toFloat()).coerceIn(0f, 1f)

    val contextBudgetStatus: ContextBudgetStatus
        get() {
            val pendingContent = buildUserMessageContent(input, pendingAttachment)
            val pendingTokens = if (pendingContent.isEmpty()) {
                0
            } else {
                ContextTrimmer.estimateMessageTokens(ChatMessage.user(pendingContent))
            }
            return contextBudgetStatus(
                model = selectedModel,
                estimatedInputTokens = estimatedContextTokens + pendingTokens,
                maxTokens = maxTokens,
            )
        }

    fun isReasoningExpanded(messageId: Long): Boolean =
        reasoningExpandedById[messageId] ?: showReasoningByDefault
}

internal fun ChatRole.asChatRole(): String = when (this) {
    ChatRole.USER -> ChatMessage.ROLE_USER
    ChatRole.ASSISTANT -> ChatMessage.ROLE_ASSISTANT
}

private fun nanoModelLoadStatus(info: LlmProviderInfo): ModelLoadStatus =
    if (info.availability == LlmProviderAvailability.AVAILABLE) {
        ModelLoadStatus.LOADED
    } else {
        ModelLoadStatus.UNLOADED
    }

private fun defaultModelsFor(providerInfo: LlmProviderInfo): List<LlmModel> =
    if (providerInfo.isGeminiNano) {
        listOf(
            LlmModel(
                id = GEMINI_NANO_MODEL_ID,
                contextLimit = providerInfo.contextLimitTokens.coerceAtLeast(1),
                status = nanoModelLoadStatus(providerInfo),
                displayName = providerInfo.label,
            ),
        )
    } else {
        FALLBACK_MODELS
    }

class InferenceViewModel(
    private val client: LlmClientApi,
    private val historyStore: InferenceHistoryStore? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val initialModels: List<LlmModel> = defaultModelsFor(client.providerInfo)
    private val _uiState = MutableStateFlow(
        InferenceUiState(
            models = initialModels,
            selectedModelId = initialModels.first().id,
            providerInfo = client.providerInfo,
        ),
    )
    val uiState: StateFlow<InferenceUiState> = _uiState.asStateFlow()

    private var nextMessageId: Long = 1L
    private var streamJob: Job? = null
    private var activeAssistantId: Long? = null
    private var streamStartedAtMs: Long = 0L
    private var storedSessions: List<StoredInferenceSession> = emptyList()
    private var currentSessionId: String? = null
    private var historyRevision: Long = 0L
    private val historyMutex = Mutex()
    private var historyLoaded = false
    private var clearedBeforeHistoryLoad = false
    private var modelRefreshGeneration: Long = 0L

    init {
        refreshModels()
        observeProviderInfo()
        loadHistory()
    }

    private fun loadHistory() {
        val store = historyStore ?: return
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            historyMutex.withLock {
                val result = withContext(ioDispatcher) { store.load() }
                val skipLoadedSessions = clearedBeforeHistoryLoad
                if (!skipLoadedSessions) {
                    val loaded = result.sessions.sortedByDescending { it.updatedAt }
                    val existingIds = storedSessions.map { it.id }.toSet()
                    storedSessions = (storedSessions + loaded.filterNot { it.id in existingIds })
                        .sortedByDescending { it.updatedAt }
                }
                historyLoaded = true
                val notice = if (skipLoadedSessions) {
                    null
                } else {
                    when (result.issue) {
                        HistoryLoadIssue.CORRUPTED -> "Saved conversation history was unreadable and was reset."
                        HistoryLoadIssue.VERSION_MISMATCH -> "Saved conversation history used an unsupported version and was ignored."
                        null -> null
                    }
                }
                _uiState.update { state ->
                    state.copy(
                        sessionHistory = storedSessions.map { it.summary() },
                        historyNotice = notice ?: state.historyNotice,
                    )
                }
            }
        }
    }

    fun dismissHistoryNotice() {
        _uiState.update { it.copy(historyNotice = null) }
    }

    fun saveCurrentSession() {
        persistCurrentSession()
    }

    private fun persistCurrentSession() {
        val state = _uiState.value
        if (state.messages.isEmpty()) {
            val sessionId = currentSessionId ?: return
            storedSessions = storedSessions.filterNot { it.id == sessionId }
            currentSessionId = null
            historyRevision += 1
            _uiState.update { current ->
                current.copy(
                    sessionHistory = storedSessions.map { it.summary() },
                    currentSessionId = null,
                    currentSessionTitle = "New session",
                )
            }
            launchHistorySave()
            return
        }
        val now = clock()
        val sessionId = currentSessionId ?: UUID.randomUUID().toString().also { currentSessionId = it }
        val existing = storedSessions.firstOrNull { it.id == sessionId }
        val stored = StoredInferenceSession(
            id = sessionId,
            title = existing?.title?.takeIf { it.isNotBlank() } ?: autoSessionTitle(state.messages),
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            selectedModelId = state.selectedModelId,
            providerId = state.providerInfo.id,
            providerLabel = state.providerInfo.label,
            systemPromptPresetId = state.systemPromptPresetId,
            customSystemPrompt = state.customSystemPrompt,
            showReasoningByDefault = state.showReasoningByDefault,
            pinnedMessageIds = state.pinnedMessageIds.toList(),
            excludedMessageIds = state.excludedMessageIds.toList(),
            reasoningExpandedById = state.reasoningExpandedById.mapKeys { it.key.toString() },
            sourceLabel = state.currentSourceLabel,
            messages = state.messages.map { it.toStored() },
        )
        storedSessions = (storedSessions.filterNot { it.id == sessionId } + stored)
            .sortedByDescending { it.updatedAt }
        historyRevision += 1
        _uiState.update { current ->
            current.copy(
                sessionHistory = storedSessions.map { it.summary() },
                currentSessionId = sessionId,
                currentSessionTitle = stored.title,
            )
        }
        launchHistorySave()
    }

    private fun launchHistorySave() {
        val store = historyStore ?: return
        val revision = historyRevision
        viewModelScope.launch {
            historyMutex.withLock {
                val snapshot = storedSessions
                val outcome = withContext(ioDispatcher) {
                    try {
                        Result.success(store.save(snapshot))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        Result.failure(error)
                    }
                }
                outcome.onSuccess { saved ->
                    if (revision == historyRevision) {
                        storedSessions = saved
                        _uiState.update { current ->
                            current.copy(
                                sessionHistory = saved.map { it.summary() },
                                historyNotice = current.historyNotice
                                    ?.takeUnless { it == HISTORY_SAVE_FAILED_NOTICE },
                            )
                        }
                    }
                }.onFailure {
                    _uiState.update { current ->
                        current.copy(historyNotice = HISTORY_SAVE_FAILED_NOTICE)
                    }
                }
            }
        }
    }

    fun loadSession(sessionId: String) {
        if (_uiState.value.isStreaming) return
        val stored = storedSessions.firstOrNull { it.id == sessionId } ?: return
        val restoredMessages = stored.messages.map { it.toUi() }
        val restoredIds = restoredMessages.map { it.id }.toSet()
        nextMessageId = (restoredMessages.maxOfOrNull { it.id } ?: 0L) + 1L
        currentSessionId = stored.id
        _uiState.update { state ->
            state.copy(
                input = "",
                pendingAttachment = null,
                attachmentError = null,
                messages = restoredMessages,
                isStreaming = false,
                loadingModelId = null,
                selectedModelId = stored.selectedModelId
                    ?.takeIf { id -> state.models.any { it.id == id } }
                    ?: state.selectedModelId.takeIf { id -> state.models.any { it.id == id } }
                    ?: state.models.firstOrNull()?.id
                    ?: state.selectedModelId,
                systemPromptPresetId = stored.systemPromptPresetId
                    .takeIf { id -> SYSTEM_PROMPT_PRESETS.any { it.id == id } }
                    ?: DEFAULT_SYSTEM_PROMPT_PRESET_ID,
                customSystemPrompt = stored.customSystemPrompt,
                showReasoningByDefault = stored.showReasoningByDefault,
                reasoningExpandedById = stored.reasoningExpandedById
                    .mapNotNull { (key, value) -> key.toLongOrNull()?.let { it to value } }
                    .toMap()
                    .filterKeys { it in restoredIds },
                pinnedMessageIds = stored.pinnedMessageIds.filter { it in restoredIds }.toSet(),
                excludedMessageIds = stored.excludedMessageIds.filter { it in restoredIds }.toSet(),
                currentSourceLabel = stored.sourceLabel,
                pendingSourceLabel = null,
                currentSessionId = stored.id,
                currentSessionTitle = stored.title,
            )
        }
    }

    fun renameSession(sessionId: String, title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return
        if (storedSessions.none { it.id == sessionId }) return
        storedSessions = storedSessions.map { session ->
            if (session.id == sessionId) session.copy(title = trimmed) else session
        }
        historyRevision += 1
        _uiState.update { state ->
            state.copy(
                sessionHistory = storedSessions.map { it.summary() },
                currentSessionTitle = if (currentSessionId == sessionId) trimmed else state.currentSessionTitle,
            )
        }
        launchHistorySave()
    }

    fun deleteSession(sessionId: String) {
        if (storedSessions.none { it.id == sessionId }) return
        storedSessions = storedSessions.filterNot { it.id == sessionId }
        val deletingCurrent = currentSessionId == sessionId
        if (deletingCurrent) currentSessionId = null
        historyRevision += 1
        _uiState.update { state ->
            val updated = state.copy(
                sessionHistory = storedSessions.map { it.summary() },
                currentSessionId = if (state.currentSessionId == sessionId) null else state.currentSessionId,
                currentSessionTitle = if (deletingCurrent) "New session" else state.currentSessionTitle,
            )
            if (deletingCurrent) updated.withClearedConversation() else updated
        }
        if (deletingCurrent) cancelActiveStream()
        launchHistorySave()
    }

    fun clearAllSessions() {
        if (!historyLoaded) clearedBeforeHistoryLoad = true
        storedSessions = emptyList()
        currentSessionId = null
        historyRevision += 1
        cancelActiveStream()
        _uiState.update { state ->
            state.withClearedConversation().copy(
                sessionHistory = emptyList(),
                historyNotice = null,
            )
        }
        launchHistorySave()
    }

    private fun cancelActiveStream() {
        activeAssistantId = null
        streamJob?.cancel()
        streamJob = null
    }

    private fun InferenceUiState.withClearedConversation(): InferenceUiState = copy(
        input = "",
        pendingAttachment = null,
        attachmentError = null,
        messages = emptyList(),
        isStreaming = false,
        loadingModelId = null,
        systemPromptPresetId = DEFAULT_SYSTEM_PROMPT_PRESET_ID,
        customSystemPrompt = "",
        reasoningExpandedById = emptyMap(),
        pinnedMessageIds = emptySet(),
        excludedMessageIds = emptySet(),
        currentSourceLabel = null,
        pendingSourceLabel = null,
        currentSessionId = null,
        currentSessionTitle = "New session",
    )

    private fun InferenceUiState.withMetadataPrunedToMessages(): InferenceUiState {
        val survivingIds = messages.map { it.id }.toSet()
        return copy(
            pinnedMessageIds = pinnedMessageIds.filter { it in survivingIds }.toSet(),
            excludedMessageIds = excludedMessageIds.filter { it in survivingIds }.toSet(),
            reasoningExpandedById = reasoningExpandedById.filterKeys { it in survivingIds },
        )
    }

    private fun resetConversationState() {
        cancelActiveStream()
        _uiState.update { it.withClearedConversation() }
    }

    private fun observeProviderInfo() {
        viewModelScope.launch {
            client.providerInfoFlow().collect { info -> applyProviderInfo(info) }
        }
    }

    private fun applyProviderInfo(info: LlmProviderInfo) {
        val current = _uiState.value
        if (current.providerInfo == info) return
        val providerChanged = current.providerInfo.id != info.id ||
            current.providerInfo.isGeminiNano != info.isGeminiNano
        _uiState.update { state ->
            val updatedModels = when {
                info.isGeminiNano -> {
                    val status = nanoModelLoadStatus(info)
                    if (providerChanged || state.models.none { it.id == GEMINI_NANO_MODEL_ID }) {
                        listOf(
                            LlmModel(
                                id = GEMINI_NANO_MODEL_ID,
                                contextLimit = info.contextLimitTokens.coerceAtLeast(1),
                                status = status,
                                displayName = info.label,
                            ),
                        )
                    } else {
                        state.models.map { model ->
                            if (model.id == GEMINI_NANO_MODEL_ID) {
                                model.copy(
                                    contextLimit = info.contextLimitTokens.coerceAtLeast(1),
                                    status = status,
                                )
                            } else {
                                model
                            }
                        }
                    }
                }

                providerChanged && !info.isGeminiNano -> FALLBACK_MODELS
                else -> state.models
            }
            val selection = state.selectedModelId
                .takeIf { id -> updatedModels.any { it.id == id } }
                ?: if (info.isGeminiNano) GEMINI_NANO_MODEL_ID else updatedModels.first().id
            state.copy(
                providerInfo = info,
                models = updatedModels,
                selectedModelId = selection,
            )
        }
        if (providerChanged) {
            if (info.isGeminiNano) {
                modelRefreshGeneration += 1
                _uiState.update { it.copy(isRefreshingModels = false) }
            } else {
                refreshModels()
            }
        }
    }

    fun refreshModels() {
        val provider = _uiState.value.providerInfo
        val generation = ++modelRefreshGeneration
        _uiState.update { it.copy(isRefreshingModels = true) }
        viewModelScope.launch {
            val fetched = runCatching { client.fetchModels() }.getOrNull()
            if (generation != modelRefreshGeneration) return@launch
            val state = _uiState.value
            if (state.providerInfo.id != provider.id ||
                state.providerInfo.isGeminiNano != provider.isGeminiNano ||
                state.providerInfo.contextLimitTokens != provider.contextLimitTokens
            ) {
                _uiState.update { it.copy(isRefreshingModels = false) }
                return@launch
            }
            val fallback = defaultModelsFor(state.providerInfo)
            val resolved = fetched?.takeIf { it.isNotEmpty() } ?: fallback
            _uiState.update { current ->
                val selection = current.selectedModelId
                    .takeIf { id -> resolved.any { it.id == id } }
                    ?: resolved.first().id
                current.copy(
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
        _uiState.update { state ->
            state.copy(
                input = text,
                pendingSourceLabel = if (text.isEmpty()) null else state.pendingSourceLabel,
            )
        }
    }

    fun applyPromptTemplate(template: PromptTemplate) {
        _uiState.update { it.copy(input = template.body) }
    }

    fun attachTextFile(name: String, bytes: ByteArray) {
        when (val result = parseTextAttachment(name, bytes)) {
            is AttachmentParseResult.Success -> _uiState.update {
                it.copy(pendingAttachment = result.attachment, attachmentError = null)
            }

            is AttachmentParseResult.Failure -> _uiState.update {
                it.copy(attachmentError = result.message)
            }
        }
    }

    fun handleAttachmentReadFailure(message: String) {
        _uiState.update { it.copy(attachmentError = message) }
    }

    fun clearAttachment() {
        _uiState.update { it.copy(pendingAttachment = null, attachmentError = null) }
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
        val finishedAt = clock()
        activeAssistantId = null
        streamJob?.cancel()
        streamJob = null
        _uiState.update { state ->
            state.copy(
                isStreaming = false,
                loadingModelId = null,
                messages = state.messages.map { message ->
                    if (message.id == assistantId && message.role == ChatRole.ASSISTANT) {
                        message.copy(
                            stopped = true,
                            stats = buildGenerationStats(streamStartedAtMs, finishedAt, message.content, message.reasoning),
                        )
                    } else {
                        message
                    }
                },
            )
        }
        persistCurrentSession()
        refreshModels()
    }

    /** Starts a fresh conversation, cancelling generation and clearing context. */
    fun newSession() {
        if (_uiState.value.isStreaming) {
            stopGeneration()
        } else {
            persistCurrentSession()
        }
        currentSessionId = null
        resetConversationState()
    }

    /** Dismisses the session source chip and follow-up suggestions. */
    fun clearSourceContext() {
        _uiState.update { it.copy(currentSourceLabel = null, pendingSourceLabel = null) }
        persistCurrentSession()
    }

    /** Entry point for `onSendToInference` payloads from other workbench modes. */
    fun consumeInitialPrompt(prompt: String, sourceLabel: String? = null) {
        if (prompt.isBlank()) return
        if (_uiState.value.isStreaming) {
            _uiState.update {
                it.copy(
                    input = prompt,
                    currentSourceLabel = sourceLabel ?: it.currentSourceLabel,
                    pendingSourceLabel = sourceLabel,
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                input = prompt,
                currentSourceLabel = sourceLabel ?: it.currentSourceLabel,
                pendingSourceLabel = sourceLabel,
            )
        }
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
        val placeholder = newAssistantPlaceholder(assistantId, state)
        _uiState.update { current ->
            current.copy(
                maxTokens = retryMaxTokens,
                messages = withoutTruncated + placeholder,
                isStreaming = true,
                loadingModelId = current.selectedModelId,
            ).withMetadataPrunedToMessages()
        }
        startStream(assistantId)
    }

    fun deleteMessage(messageId: Long) {
        if (_uiState.value.isStreaming) return
        if (_uiState.value.messages.none { it.id == messageId }) return
        _uiState.update { state ->
            state.copy(
                messages = state.messages.filterNot { it.id == messageId },
                pinnedMessageIds = state.pinnedMessageIds - messageId,
                excludedMessageIds = state.excludedMessageIds - messageId,
                reasoningExpandedById = state.reasoningExpandedById - messageId,
            )
        }
        persistCurrentSession()
    }

    fun regenerateAssistant(messageId: Long) {
        val state = _uiState.value
        if (state.isStreaming) return
        val assistantIndex = state.messages.indexOfFirst { it.id == messageId && it.role == ChatRole.ASSISTANT }
        if (assistantIndex < 0) return
        val hasUserBefore = state.messages.take(assistantIndex).any { it.role == ChatRole.USER }
        if (!hasUserBefore) return
        val kept = state.messages.take(assistantIndex)
        val newAssistantId = nextMessageId++
        val placeholder = newAssistantPlaceholder(newAssistantId, state)
        _uiState.update { current ->
            current.copy(
                messages = kept + placeholder,
                isStreaming = true,
                loadingModelId = current.selectedModelId,
            ).withMetadataPrunedToMessages()
        }
        startStream(newAssistantId)
    }

    fun editAndResend(userMessageId: Long, newText: String) {
        val state = _uiState.value
        if (state.isStreaming) return
        val text = newText.trim()
        if (text.isEmpty()) return
        val userIndex = state.messages.indexOfFirst { it.id == userMessageId && it.role == ChatRole.USER }
        if (userIndex < 0) return
        val keptBefore = state.messages.take(userIndex)
        val updatedUser = state.messages[userIndex].copy(content = text)
        val newAssistantId = nextMessageId++
        val placeholder = newAssistantPlaceholder(newAssistantId, state)
        _uiState.update { current ->
            current.copy(
                input = "",
                pendingAttachment = null,
                attachmentError = null,
                messages = keptBefore + updatedUser + placeholder,
                isStreaming = true,
                loadingModelId = current.selectedModelId,
                excludedMessageIds = current.excludedMessageIds - userMessageId,
            ).withMetadataPrunedToMessages()
        }
        startStream(newAssistantId)
    }

    fun togglePinned(messageId: Long) {
        val state = _uiState.value
        if (state.isStreaming) return
        if (state.messages.none { it.id == messageId }) return
        _uiState.update { current ->
            if (messageId in current.pinnedMessageIds) {
                current.copy(pinnedMessageIds = current.pinnedMessageIds - messageId)
            } else {
                current.copy(
                    pinnedMessageIds = current.pinnedMessageIds + messageId,
                    excludedMessageIds = current.excludedMessageIds - messageId,
                )
            }
        }
        persistCurrentSession()
    }

    fun removeFromContext(messageId: Long) {
        val state = _uiState.value
        if (state.isStreaming) return
        if (state.messages.none { it.id == messageId }) return
        _uiState.update { current ->
            current.copy(
                excludedMessageIds = current.excludedMessageIds + messageId,
                pinnedMessageIds = current.pinnedMessageIds - messageId,
            )
        }
        persistCurrentSession()
    }

    fun restoreToContext(messageId: Long) {
        val state = _uiState.value
        if (state.isStreaming) return
        if (messageId !in state.excludedMessageIds || state.messages.none { it.id == messageId }) return
        _uiState.update { current ->
            current.copy(excludedMessageIds = current.excludedMessageIds - messageId)
        }
        persistCurrentSession()
    }

    fun setSystemPromptPreset(presetId: String) {
        if (SYSTEM_PROMPT_PRESETS.none { it.id == presetId }) return
        _uiState.update { it.copy(systemPromptPresetId = presetId) }
        persistCurrentSession()
    }

    fun setCustomSystemPrompt(text: String) {
        _uiState.update { it.copy(customSystemPrompt = text) }
    }

    fun setShowReasoningByDefault(enabled: Boolean) {
        _uiState.update { it.copy(showReasoningByDefault = enabled) }
        persistCurrentSession()
    }

    fun toggleMessageReasoning(messageId: Long) {
        val state = _uiState.value
        if (state.messages.none { it.id == messageId }) return
        val currentExpanded = state.isReasoningExpanded(messageId)
        _uiState.update {
            it.copy(reasoningExpandedById = it.reasoningExpandedById + (messageId to !currentExpanded))
        }
        persistCurrentSession()
    }

    private fun newAssistantPlaceholder(assistantId: Long, state: InferenceUiState): ChatUiMessage =
        ChatUiMessage(
            id = assistantId,
            role = ChatRole.ASSISTANT,
            providerLabel = state.providerInfo.label,
            actualModelId = state.selectedModelId,
        )

    private fun sendCurrentInput() {
        val state = _uiState.value
        if (state.isStreaming) return
        val text = state.input.trim()
        val attachment = state.pendingAttachment
        if (text.isEmpty() && attachment == null) return

        val content = buildUserMessageContent(text, attachment)
        val userMessage = ChatUiMessage(
            id = nextMessageId++,
            role = ChatRole.USER,
            content = content,
            sourceLabel = state.pendingSourceLabel,
            attachmentName = attachment?.name,
        )
        val assistantId = nextMessageId++
        val assistantMessage = newAssistantPlaceholder(assistantId, state)
        _uiState.update {
            it.copy(
                input = "",
                pendingAttachment = null,
                pendingSourceLabel = null,
                attachmentError = null,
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
        val prepared = prepareRequestHistory(
            uiMessages = snapshot.messages,
            systemPrompt = snapshot.effectiveSystemPrompt,
            pinnedMessageIds = snapshot.pinnedMessageIds,
            excludedMessageIds = snapshot.excludedMessageIds,
            excludeAssistantId = assistantId,
        )
        val trimmed = ContextTrimmer.trim(
            messages = prepared.messages,
            modelId = model.id,
            budgetTokens = (model.contextLimit - ContextTrimmer.SAFETY_MARGIN_TOKENS).coerceAtLeast(1),
            pinnedIndices = prepared.pinnedIndices,
        )
        val request = ChatRequest(
            model = model.id,
            messages = trimmed,
            maxTokens = snapshot.maxTokens,
        )

        activeAssistantId = assistantId
        streamStartedAtMs = clock()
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
                        is ChatStreamEvent.ProviderSelected -> {
                            updateAssistant(assistantId) { message ->
                                message.copy(
                                    providerLabel = event.providerLabel,
                                    actualModelId = event.modelId,
                                    fallbackUsed = event.fallbackUsed,
                                )
                            }
                        }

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
                            val finishedAt = clock()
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
                                                stats = buildGenerationStats(
                                                    startedAtMs = streamStartedAtMs,
                                                    finishedAtMs = finishedAt,
                                                    content = message.content,
                                                    reasoning = message.reasoning,
                                                ),
                                            )
                                        } else {
                                            message
                                        }
                                    },
                                )
                            }
                            persistCurrentSession()
                        }
                    }
                }
                if (activeAssistantId == assistantId) {
                    activeAssistantId = null
                    val finishedAt = clock()
                    refreshModels()
                    _uiState.update { state ->
                        if (state.isStreaming) {
                            state.copy(
                                isStreaming = false,
                                loadingModelId = null,
                                messages = state.messages.map { message ->
                                    if (message.id == assistantId) {
                                        message.copy(
                                            stats = message.stats ?: buildGenerationStats(
                                                startedAtMs = streamStartedAtMs,
                                                finishedAtMs = finishedAt,
                                                content = message.content,
                                                reasoning = message.reasoning,
                                            ),
                                        )
                                    } else {
                                        message
                                    }
                                },
                            )
                        } else {
                            state
                        }
                    }
                    persistCurrentSession()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (activeAssistantId == assistantId) {
                    activeAssistantId = null
                    val finishedAt = clock()
                    refreshModels()
                    _uiState.update { state ->
                        state.copy(
                            isStreaming = false,
                            loadingModelId = null,
                            messages = state.messages.map { message ->
                                if (message.id == assistantId) {
                                    message.copy(
                                        error = error.message ?: error::class.simpleName ?: "Request failed",
                                        stats = buildGenerationStats(
                                            startedAtMs = streamStartedAtMs,
                                            finishedAtMs = finishedAt,
                                            content = message.content,
                                            reasoning = message.reasoning,
                                        ),
                                    )
                                } else {
                                    message
                                }
                            },
                        )
                    }
                    persistCurrentSession()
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
        private const val HISTORY_SAVE_FAILED_NOTICE = "Unable to save conversation history."

        fun factory(
            client: LlmClientApi,
            historyStore: InferenceHistoryStore? = null,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { InferenceViewModel(client = client, historyStore = historyStore) }
        }
    }
}

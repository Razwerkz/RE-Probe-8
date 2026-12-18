package com.redline.reprobe8.inference

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.redline.reprobe8.llm.DEFAULT_MAX_TOKENS
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.ModelLoadStatus
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.llm.isGeminiNano
import com.redline.reprobe8.plugin.theme.ReProbeColors
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun InferenceScreen(
    client: LlmClientApi,
    serverStatus: ServerStatus,
    providerInfo: LlmProviderInfo,
    llmBaseUrl: String,
    onOpenSettings: () -> Unit,
    onRetryConnection: () -> Unit,
    initialPrompt: String? = null,
    initialSourceLabel: String? = null,
    onPromptConsumed: () -> Unit = {},
    onSendToInference: (String) -> Unit = {},
    viewModel: InferenceViewModel = viewModel(
        key = "inference",
        factory = InferenceViewModel.factory(client),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = remember(context) {
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    }
    val scope = rememberCoroutineScope()

    fun copyText(text: String, feedback: String = "Copied") {
        clipboard?.setPrimaryClip(ClipData.newPlainText("RE Probe 8", text))
        Toast.makeText(context, feedback, Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(initialPrompt, initialSourceLabel) {
        if (!initialPrompt.isNullOrBlank()) {
            viewModel.consumeInitialPrompt(initialPrompt, initialSourceLabel)
            onPromptConsumed()
        }
    }

    val listState = rememberLazyListState()
    val lastMessage = state.messages.lastOrNull()
    var autoFollow by remember { mutableStateOf(true) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchOnlyMatches by rememberSaveable { mutableStateOf(false) }
    var currentMatchPosition by rememberSaveable { mutableStateOf(-1) }
    var showContextDialog by rememberSaveable { mutableStateOf(false) }
    var showPromptDialog by rememberSaveable { mutableStateOf(false) }
    var showHistoryDialog by rememberSaveable { mutableStateOf(false) }
    var editingMessageId by rememberSaveable { mutableStateOf<Long?>(null) }

    val searchMatches = remember(state.messages, searchQuery) {
        searchConversation(state.messages, searchQuery)
    }
    val searchActive = searchOpen && searchQuery.isNotBlank()
    val displayedMessages = remember(state.messages, searchMatches, searchOnlyMatches, searchActive) {
        if (searchActive && searchOnlyMatches) {
            val matchIds = searchMatches.map { it.messageId }.toSet()
            state.messages.filter { it.id in matchIds }
        } else {
            state.messages
        }
    }

    fun jumpToMatch(position: Int) {
        val match = searchMatches.getOrNull(position) ?: return
        currentMatchPosition = position
        val targetIndex = if (searchActive && searchOnlyMatches) {
            displayedMessages.indexOfFirst { it.id == match.messageId }
        } else {
            state.messages.indexOfFirst { it.id == match.messageId }
        }
        if (targetIndex >= 0) {
            autoFollow = false
            scope.launch { listState.animateScrollToItem(targetIndex) }
        }
    }

    val attachmentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) { readAttachment(context, uri) }
                when (result) {
                    is AttachmentReadResult.Success -> viewModel.attachTextFile(result.name, result.bytes)
                    is AttachmentReadResult.Failure -> viewModel.handleAttachmentReadFailure(result.message)
                }
            }
        }
    }

    LaunchedEffect(state.messages.isEmpty(), lastMessage?.id) {
        val resetToTail = state.messages.isEmpty() ||
            (lastMessage?.role == ChatRole.ASSISTANT &&
                lastMessage.content.isEmpty() &&
                lastMessage.reasoning.isEmpty() &&
                !lastMessage.stopped &&
                lastMessage.error == null)
        if (resetToTail) {
            autoFollow = nextAutoFollow(
                currentlyFollowing = autoFollow,
                scrolling = false,
                atBottom = false,
                resetToTail = true,
            )
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            autoFollow = nextAutoFollow(
                currentlyFollowing = autoFollow,
                scrolling = scrolling,
                atBottom = listState.isAtBottom(),
            )
        }
    }

    LaunchedEffect(searchQuery, searchOpen) {
        currentMatchPosition = -1
        autoFollow = autoFollowAfterSearchChange(
            currentlyFollowing = autoFollow,
            searchActive = searchOpen && searchQuery.isNotBlank(),
            searchQueryBlank = searchQuery.isBlank(),
            searchOpen = searchOpen,
        )
    }

    LaunchedEffect(searchMatches.size) {
        currentMatchPosition = clampSearchMatchPosition(currentMatchPosition, searchMatches.size)
    }

    LaunchedEffect(
        displayedMessages.size,
        lastMessage?.content?.length,
        lastMessage?.reasoning?.length,
        autoFollow,
        searchActive,
    ) {
        if (autoFollow && !searchActive && !listState.isScrollInProgress && displayedMessages.isNotEmpty()) {
            listState.scrollToItem(
                index = displayedMessages.lastIndex,
                scrollOffset = Int.MAX_VALUE,
            )
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReProbeColors.Charcoal)
            .imePadding(),
    ) {
        InferenceControls(
            state = state,
            providerLabel = providerInfo.label,
            onSelectModel = viewModel::selectModel,
            onRefreshModels = viewModel::refreshModels,
            onSelectMaxTokens = viewModel::selectMaxTokens,
            onNewSession = viewModel::newSession,
            onOpenContext = { showContextDialog = true },
            onOpenSystemPrompt = { showPromptDialog = true },
            onOpenHistory = { showHistoryDialog = true },
            onToggleReasoningDefault = { viewModel.setShowReasoningByDefault(!state.showReasoningByDefault) },
            onCopyConversation = {
                copyText(conversationToMarkdown(state.messages), "Conversation copied")
            },
            onToggleSearch = {
                searchOpen = !searchOpen
                if (!searchOpen) {
                    searchQuery = ""
                    searchOnlyMatches = false
                    currentMatchPosition = -1
                }
            },
        )

        if (searchOpen) {
            SearchPanel(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                onlyMatches = searchOnlyMatches,
                onToggleOnlyMatches = { searchOnlyMatches = !searchOnlyMatches },
                matchCount = searchMatches.size,
                currentPosition = currentMatchPosition,
                onPrevious = {
                    val next = nextSearchMatchPosition(currentMatchPosition, searchMatches.size, forward = false)
                    jumpToMatch(next)
                },
                onNext = {
                    val next = nextSearchMatchPosition(currentMatchPosition, searchMatches.size, forward = true)
                    jumpToMatch(next)
                },
                onLatest = {
                    searchQuery = ""
                    searchOnlyMatches = false
                    currentMatchPosition = -1
                    autoFollow = true
                },
            )
        }

        Box(modifier = Modifier.weight(1f)) {
            if (state.messages.isEmpty()) {
                EmptyChatState(
                    state = state,
                    providerInfo = providerInfo,
                    serverStatus = serverStatus,
                    llmBaseUrl = llmBaseUrl,
                    onOpenSettings = onOpenSettings,
                    onRetryConnection = {
                        onRetryConnection()
                        viewModel.refreshModels()
                    },
                    onApplyPromptTemplate = viewModel::applyPromptTemplate,
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(listState) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                                        autoFollow = nextAutoFollow(
                                            currentlyFollowing = autoFollow,
                                            scrolling = true,
                                            atBottom = false,
                                            userDragStarted = true,
                                        )
                                    }
                                    if (!change.pressed) break
                                }
                            }
                        },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(displayedMessages, key = { it.id }) { message ->
                        val isLast = message.id == lastMessage?.id
                        MessageBubble(
                            message = message,
                            isStreaming = state.isStreaming && isLast,
                            loadingModelId = if (isLast) state.loadingModelId else null,
                            reasoningExpanded = state.isReasoningExpanded(message.id),
                            onToggleReasoning = { viewModel.toggleMessageReasoning(message.id) },
                            onRetryTruncated = { viewModel.retryTruncated() },
                            actionsEnabled = !state.isStreaming,
                            onCopy = {
                                copyText(messageCopyText(message), "Message copied")
                            },
                            onEdit = if (message.role == ChatRole.USER) {
                                { editingMessageId = message.id }
                            } else {
                                null
                            },
                            onRegenerate = if (message.role == ChatRole.ASSISTANT) {
                                { viewModel.regenerateAssistant(message.id) }
                            } else {
                                null
                            },
                            onDelete = { viewModel.deleteMessage(message.id) },
                            onCopyCode = { code -> copyText(code, "Code copied") },
                        )
                    }
                }
            }
        }

        Composer(
            input = state.input,
            isStreaming = state.isStreaming,
            hasMessages = state.messages.isNotEmpty(),
            pendingAttachment = state.pendingAttachment,
            attachmentError = state.attachmentError,
            currentSourceLabel = state.currentSourceLabel,
            onInputChange = viewModel::updateInput,
            onSend = { viewModel.sendMessage() },
            onStop = viewModel::stopGeneration,
            onAttach = {
                attachmentLauncher.launch(
                    arrayOf("text/*", "application/json", "application/x-markdown", "application/octet-stream"),
                )
            },
            onClearAttachment = viewModel::clearAttachment,
            onClearSource = viewModel::clearSourceContext,
            onApplyPromptTemplate = viewModel::applyPromptTemplate,
        )
    }

    val editingMessage = editingMessageId?.let { id ->
        state.messages.firstOrNull { it.id == id && it.role == ChatRole.USER }
    }
    if (editingMessage != null) {
        var editText by remember(editingMessage.id) { mutableStateOf(editingMessage.content) }
        AlertDialog(
            onDismissRequest = { editingMessageId = null },
            title = {
                Text(text = "EDIT MESSAGE", style = MaterialTheme.typography.titleMedium)
            },
            text = {
                OutlinedTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodyMedium,
                    minLines = 3,
                    maxLines = 8,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.editAndResend(editingMessage.id, editText)
                        editingMessageId = null
                    },
                    enabled = editText.isNotBlank() && !state.isStreaming,
                ) {
                    Text("RESEND", style = MaterialTheme.typography.labelMedium)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingMessageId = null }) {
                    Text("CANCEL", style = MaterialTheme.typography.labelMedium)
                }
            },
        )
    }

    if (showContextDialog) {
        ContextDialog(
            state = state,
            onDismiss = { showContextDialog = false },
            onTogglePinned = viewModel::togglePinned,
            onRemoveFromContext = viewModel::removeFromContext,
            onRestoreToContext = viewModel::restoreToContext,
        )
    }

    if (showPromptDialog) {
        SystemPromptDialog(
            state = state,
            onSelectPreset = viewModel::setSystemPromptPreset,
            onCustomChange = viewModel::setCustomSystemPrompt,
            onDismiss = {
                viewModel.saveCurrentSession()
                showPromptDialog = false
            },
        )
    }

    if (showHistoryDialog) {
        HistoryDialog(
            state = state,
            onDismiss = { showHistoryDialog = false },
            onSaveCurrent = { viewModel.saveCurrentSession() },
            onLoadSession = { id ->
                viewModel.loadSession(id)
                showHistoryDialog = false
            },
            onRenameSession = { id, title -> viewModel.renameSession(id, title) },
            onDeleteSession = viewModel::deleteSession,
            onClearAll = viewModel::clearAllSessions,
            onDismissNotice = viewModel::dismissHistoryNotice,
        )
    }
}

@Composable
private fun SearchPanel(
    query: String,
    onQueryChange: (String) -> Unit,
    onlyMatches: Boolean,
    onToggleOnlyMatches: () -> Unit,
    matchCount: Int,
    currentPosition: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onLatest: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = ReProbeColors.Steel,
        contentColor = ReProbeColors.TextPrimary,
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(
                        text = "Search messages…",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                },
                textStyle = MaterialTheme.typography.bodySmall,
                singleLine = true,
            )
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (matchCount == 0) "0 / 0" else "${currentPosition + 1} / $matchCount",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = onToggleOnlyMatches,
                    enabled = query.isNotBlank(),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = if (onlyMatches) "ONLY MATCHES: ON" else "ONLY MATCHES: OFF",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (onlyMatches) ReProbeColors.Crimson else ReProbeColors.TextSecondary,
                    )
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onPrevious,
                    enabled = matchCount > 0,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("PREV", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                }
                TextButton(
                    onClick = onNext,
                    enabled = matchCount > 0,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("NEXT", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                }
                TextButton(
                    onClick = onLatest,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("LATEST", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Crimson)
                }
            }
        }
    }
}

@Composable
private fun InferenceControls(
    state: InferenceUiState,
    providerLabel: String,
    onSelectModel: (String) -> Unit,
    onRefreshModels: () -> Unit,
    onSelectMaxTokens: (Int) -> Unit,
    onNewSession: () -> Unit,
    onOpenContext: () -> Unit,
    onOpenSystemPrompt: () -> Unit,
    onOpenHistory: () -> Unit,
    onToggleReasoningDefault: () -> Unit,
    onCopyConversation: () -> Unit,
    onToggleSearch: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = ReProbeColors.Steel,
        contentColor = ReProbeColors.TextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                text = "PROVIDER // $providerLabel",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ModelPicker(
                    state = state,
                    onSelectModel = onSelectModel,
                    onOpen = onRefreshModels,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                TextButton(
                    onClick = onRefreshModels,
                    enabled = !state.isRefreshingModels,
                ) {
                    Text(
                        text = if (state.isRefreshingModels) "SYNC" else "REFRESH",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "MAX_TOKENS",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MAX_TOKEN_OPTIONS.forEach { option ->
                        TokenOption(
                            value = option,
                            selected = state.maxTokens == option,
                            onClick = { onSelectMaxTokens(option) },
                        )
                    }
                }
            }

            if (state.showTokenFloorWarning) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "⚠ LOW TOKEN BUDGET — reasoning models may return an empty reply below 512 tokens.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Warning,
                )
            }

            val budgetStatus = state.contextBudgetStatus
            if (budgetStatus.message != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = budgetStatus.message,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Danger,
                )
            }

            Spacer(Modifier.height(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "CONTEXT",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = state.contextUsageLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = ReProbeColors.TextPrimary,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${(state.contextUsageFraction * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.width(4.dp))
                val canStartNewSession = state.messages.isNotEmpty() || state.isStreaming || state.input.isNotEmpty()
                TextButton(
                    onClick = onNewSession,
                    enabled = canStartNewSession,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = "NEW SESSION",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (canStartNewSession) ReProbeColors.Crimson else ReProbeColors.TextSecondary,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(ReProbeColors.Border, RoundedCornerShape(2.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(state.contextUsageFraction.coerceIn(0f, 1f))
                        .height(4.dp)
                        .background(
                            if (state.contextUsageFraction > 0.85f) ReProbeColors.Warning else ReProbeColors.Crimson,
                            RoundedCornerShape(2.dp),
                        ),
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onOpenContext,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("CONTEXT DETAILS", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                }
                TextButton(
                    onClick = onOpenSystemPrompt,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("SYSTEM PROMPT", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                }
                TextButton(
                    onClick = onOpenHistory,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("HISTORY", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                }
                TextButton(
                    onClick = onToggleReasoningDefault,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = if (state.showReasoningByDefault) "REASONING: ON" else "REASONING: OFF",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                TextButton(
                    onClick = onToggleSearch,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("SEARCH", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                }
                TextButton(
                    onClick = onCopyConversation,
                    enabled = state.messages.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text(
                        text = "COPY CHAT",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (state.messages.isNotEmpty()) ReProbeColors.TextSecondary else ReProbeColors.Border,
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelPicker(
    state: InferenceUiState,
    onSelectModel: (String) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val selected = state.selectedModel

    Box(modifier = modifier) {
        OutlinedButton(
            onClick = {
                expanded = true
                onOpen()
            },
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, ReProbeColors.Border),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = selected.displayName ?: selected.id,
                        style = MaterialTheme.typography.labelMedium,
                        color = ReProbeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    ModelStatusBadge(selected.status)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${selected.contextLabel} context window",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "▾",
                style = MaterialTheme.typography.labelMedium,
                color = ReProbeColors.TextSecondary,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(ReProbeColors.Steel),
        ) {
            state.models.forEach { model ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = model.displayName ?: model.id,
                                style = MaterialTheme.typography.labelMedium,
                                color = ReProbeColors.TextPrimary,
                            )
                            Spacer(Modifier.height(3.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ModelStatusBadge(model.status)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "${model.contextLabel} context",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.TextSecondary,
                                )
                            }
                        }
                    },
                    onClick = {
                        onSelectModel(model.id)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun ModelStatusBadge(status: ModelLoadStatus) {
    val label: String
    val color: Color
    when (status) {
        ModelLoadStatus.LOADED -> {
            label = "LOADED"
            color = ReProbeColors.Online
        }
        ModelLoadStatus.SLEEPING -> {
            label = "SLEEPING"
            color = ReProbeColors.Warning
        }
        ModelLoadStatus.UNLOADED -> {
            label = "UNLOADED"
            color = ReProbeColors.TextSecondary
        }
        ModelLoadStatus.UNKNOWN -> {
            label = "UNKNOWN"
            color = ReProbeColors.TextSecondary
        }
    }
    Surface(
        shape = RoundedCornerShape(3.dp),
        color = ReProbeColors.Charcoal,
        border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontSize = 9.sp,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun TokenOption(
    value: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = if (selected) ReProbeColors.Crimson else ReProbeColors.Charcoal,
        border = BorderStroke(1.dp, if (selected) ReProbeColors.Crimson else ReProbeColors.Border),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = value.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) Color.White else ReProbeColors.TextSecondary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
        )
    }
}

internal data class InferenceReadiness(
    val title: String,
    val detail: String,
    val ready: Boolean,
)

internal fun inferenceReadiness(
    providerInfo: LlmProviderInfo,
    serverStatus: ServerStatus,
): InferenceReadiness {
    if (providerInfo.isGeminiNano) {
        return when (providerInfo.availability) {
            LlmProviderAvailability.AVAILABLE -> if (serverStatus == ServerStatus.ONLINE) {
                InferenceReadiness(
                    title = "GEMINI NANO READY",
                    detail = "Ask the active model for hardware diagnostics, snapshot analysis or reverse-engineering notes. Gemini Nano runs through Android AICore.",
                    ready = true,
                )
            } else {
                InferenceReadiness(
                    title = "GEMINI NANO NOT READY",
                    detail = "Unable to reach Gemini Nano through AICore. Check Settings → Gemini Nano (AICore).",
                    ready = false,
                )
            }

            LlmProviderAvailability.DOWNLOADABLE -> InferenceReadiness(
                title = "GEMINI NANO DOWNLOADABLE",
                detail = "Open Settings → Gemini Nano (AICore) to download the model before chatting.",
                ready = false,
            )

            LlmProviderAvailability.DOWNLOADING -> InferenceReadiness(
                title = "GEMINI NANO DOWNLOADING",
                detail = "Wait for the Gemini Nano download to finish in Settings → Gemini Nano (AICore).",
                ready = false,
            )

            LlmProviderAvailability.UNAVAILABLE -> InferenceReadiness(
                title = "GEMINI NANO UNAVAILABLE",
                detail = "Open Settings → Gemini Nano (AICore) to check or update Gemini Nano, or switch provider in Settings.",
                ready = false,
            )
        }
    }
    return if (serverStatus == ServerStatus.ONLINE) {
        InferenceReadiness(
            title = "INFERENCE SERVER READY",
            detail = "Ask the active model for hardware diagnostics, snapshot analysis or reverse-engineering notes. Gemini Nano runs through Android AICore; llama.cpp endpoints are configured in Settings (local by default).",
            ready = true,
        )
    } else {
        InferenceReadiness(
            title = "INFERENCE SERVER OFFLINE",
            detail = "Unable to reach inference server. Check the server URL in Settings and start the inference server.",
            ready = false,
        )
    }
}

@Composable
private fun EmptyChatState(
    state: InferenceUiState,
    providerInfo: LlmProviderInfo,
    serverStatus: ServerStatus,
    llmBaseUrl: String,
    onOpenSettings: () -> Unit,
    onRetryConnection: () -> Unit,
    onApplyPromptTemplate: (PromptTemplate) -> Unit,
) {
    val readiness = inferenceReadiness(providerInfo, serverStatus)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        Text(
            text = readiness.title,
            style = MaterialTheme.typography.labelSmall,
            color = if (readiness.ready) ReProbeColors.Crimson else ReProbeColors.Warning,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Model: ${state.selectedModel.displayName ?: state.selectedModelId}",
            style = MaterialTheme.typography.labelMedium,
            color = ReProbeColors.TextPrimary,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = readiness.detail,
            style = MaterialTheme.typography.bodyMedium,
            color = ReProbeColors.TextSecondary,
        )
        val endpoint = offlineEndpointText(providerInfo, llmBaseUrl)
        if (!readiness.ready && endpoint != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = endpoint,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = ReProbeColors.TextSecondary,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text("OPEN SETTINGS", style = MaterialTheme.typography.labelSmall)
            }
            OutlinedButton(
                onClick = onRetryConnection,
                enabled = !state.isRefreshingModels,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(
                    text = if (state.isRefreshingModels) "RETRYING…" else "RETRY CONNECTION",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = "QUICK PROMPTS // EDITABLE TEMPLATES",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.Crimson,
        )
        Spacer(Modifier.height(8.dp))
        QUICK_PROMPT_TEMPLATES.forEach { template ->
            OutlinedButton(
                onClick = { onApplyPromptTemplate(template) },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(
                    text = template.title,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextPrimary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatUiMessage,
    isStreaming: Boolean,
    loadingModelId: String?,
    reasoningExpanded: Boolean,
    onToggleReasoning: () -> Unit,
    onRetryTruncated: () -> Unit,
    actionsEnabled: Boolean,
    onCopy: () -> Unit,
    onEdit: (() -> Unit)?,
    onRegenerate: (() -> Unit)?,
    onDelete: () -> Unit,
    onCopyCode: (String) -> Unit,
) {
    val isUser = message.role == ChatRole.USER
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(if (isUser) 0.88f else 0.96f),
            shape = RoundedCornerShape(10.dp),
            color = if (isUser) ReProbeColors.CrimsonDim.copy(alpha = 0.55f) else ReProbeColors.Steel,
            border = BorderStroke(
                1.dp,
                if (isUser) ReProbeColors.Crimson.copy(alpha = 0.5f) else ReProbeColors.Border,
            ),
        ) {
            Column(modifier = Modifier.padding(11.dp)) {
                if (isUser) {
                    if (message.sourceLabel != null) {
                        Text(
                            text = inferenceSourceChip(message.sourceLabel),
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ReProbeColors.TextPrimary,
                    )
                } else {
                    if (loadingModelId != null) {
                        Text(
                            text = "Loading $loadingModelId...",
                            style = MaterialTheme.typography.labelMedium,
                            color = ReProbeColors.Warning,
                        )
                    }

                    val providerMetadata = assistantProviderMetadata(message)
                    if (providerMetadata != null) {
                        if (loadingModelId != null) Spacer(Modifier.height(4.dp))
                        Text(
                            text = providerMetadata,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (message.fallbackUsed) ReProbeColors.Warning else ReProbeColors.TextSecondary,
                        )
                    }

                    if (message.reasoning.isNotEmpty()) {
                        Spacer(
                            Modifier.height(
                                if (loadingModelId != null || providerMetadata != null) 8.dp else 0.dp,
                            ),
                        )
                        ThinkingBlock(
                            reasoning = message.reasoning,
                            streaming = isStreaming && message.content.isEmpty(),
                            expanded = reasoningExpanded,
                            onToggle = onToggleReasoning,
                        )
                    }

                    if (message.content.isNotEmpty()) {
                        if (message.reasoning.isNotEmpty()) Spacer(Modifier.height(8.dp))
                        MarkdownContent(
                            content = message.content,
                            streaming = isStreaming,
                            onCopyCode = onCopyCode,
                        )
                    } else if (isStreaming && message.reasoning.isEmpty() && loadingModelId == null) {
                        Text(
                            text = "▌",
                            style = MaterialTheme.typography.labelMedium,
                            color = ReProbeColors.Crimson,
                        )
                    }

                    if (message.truncated) {
                        Spacer(Modifier.height(8.dp))
                        TruncationBanner(
                            suggestedMaxTokens = message.suggestedMaxTokens ?: DEFAULT_MAX_TOKENS,
                            onRetry = onRetryTruncated,
                        )
                    }

                    if (message.stopped) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "STOPPED // Generation cancelled.",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }

                    if (message.error != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "ERROR // ${message.error}",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Danger,
                        )
                    }

                    if (message.stats != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = formatGenerationStats(message.stats),
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextSecondary,
                        )
                    }

                    if (
                        !isStreaming &&
                        loadingModelId == null &&
                        message.error == null &&
                        !message.truncated &&
                        !message.stopped &&
                        message.content.isEmpty() &&
                        message.reasoning.isEmpty()
                    ) {
                        Text(
                            text = "No content returned.",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextSecondary,
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onCopy,
                        enabled = actionsEnabled && messageCopyText(message).isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("COPY", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                    }
                    if (onEdit != null) {
                        TextButton(
                            onClick = onEdit,
                            enabled = actionsEnabled,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text("EDIT", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                        }
                    }
                    if (onRegenerate != null) {
                        val retryLabel = if (message.error != null || message.stopped || message.truncated) "RETRY" else "REGENERATE"
                        TextButton(
                            onClick = onRegenerate,
                            enabled = actionsEnabled,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text(retryLabel, style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = onDelete,
                        enabled = actionsEnabled,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("DELETE", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Danger)
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownContent(
    content: String,
    streaming: Boolean,
    onCopyCode: (String) -> Unit,
) {
    val blocks = remember(content) { parseChatMarkdown(content) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleMedium
                        2 -> MaterialTheme.typography.titleSmall
                        else -> MaterialTheme.typography.labelLarge
                    }
                    Text(
                        text = inlineMarkdown(block.text),
                        style = style,
                        color = ReProbeColors.TextPrimary,
                    )
                }

                is MarkdownBlock.Paragraph -> {
                    Text(
                        text = inlineMarkdown(block.text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = ReProbeColors.TextPrimary,
                    )
                }

                is MarkdownBlock.BulletList -> {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        block.items.forEach { item ->
                            Row {
                                Text(
                                    text = "• ",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ReProbeColors.TextSecondary,
                                )
                                Text(
                                    text = inlineMarkdown(item),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ReProbeColors.TextPrimary,
                                )
                            }
                        }
                    }
                }

                is MarkdownBlock.NumberedList -> {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        block.items.forEachIndexed { index, item ->
                            Row {
                                Text(
                                    text = "${index + 1}. ",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ReProbeColors.TextSecondary,
                                )
                                Text(
                                    text = inlineMarkdown(item),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ReProbeColors.TextPrimary,
                                )
                            }
                        }
                    }
                }

                is MarkdownBlock.CodeBlock -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(6.dp),
                        color = ReProbeColors.Charcoal,
                        border = BorderStroke(1.dp, ReProbeColors.Border),
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = (block.language ?: "code").uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.TextSecondary,
                                )
                                Spacer(Modifier.weight(1f))
                                TextButton(
                                    onClick = { onCopyCode(block.code) },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                ) {
                                    Text(
                                        text = "COPY",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ReProbeColors.Crimson,
                                    )
                                }
                            }
                            Text(
                                text = block.code,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 16.sp,
                                ),
                                color = ReProbeColors.TextPrimary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                            )
                        }
                    }
                }
            }
        }
        if (streaming) {
            Text(
                text = "▌",
                style = MaterialTheme.typography.labelMedium,
                color = ReProbeColors.Crimson,
            )
        }
    }
}

private fun inlineMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    parseMarkdownInline(text).forEach { segment ->
        when (segment) {
            is MarkdownInline.Text -> append(segment.text)
            is MarkdownInline.Code -> withStyle(
                SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    background = ReProbeColors.Charcoal,
                    color = ReProbeColors.TextPrimary,
                ),
            ) {
                append(segment.text)
            }
        }
    }
}

@Composable
private fun ThinkingBlock(
    reasoning: String,
    streaming: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, ReProbeColors.Border, RoundedCornerShape(6.dp))
            .background(ReProbeColors.Charcoal, RoundedCornerShape(6.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (streaming) "THINKING…" else "THINKING",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Crimson,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (expanded) "▾" else "▸",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
        }
        if (expanded) {
            Text(
                text = reasoning,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 16.sp,
                ),
                color = ReProbeColors.TextSecondary,
                modifier = Modifier.padding(start = 9.dp, end = 9.dp, bottom = 9.dp),
            )
        }
    }
}

@Composable
private fun TruncationBanner(
    suggestedMaxTokens: Int,
    onRetry: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = ReProbeColors.Charcoal,
        border = BorderStroke(1.dp, ReProbeColors.Warning.copy(alpha = 0.6f)),
    ) {
        Column(modifier = Modifier.padding(9.dp)) {
            Text(
                text = "TRUNCATION WARNING // The model spent its token budget on reasoning and returned no content.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Warning,
            )
            Spacer(Modifier.height(7.dp))
            Button(
                onClick = onRetry,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = "RETRY AT $suggestedMaxTokens",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
private fun Composer(
    input: String,
    isStreaming: Boolean,
    hasMessages: Boolean,
    pendingAttachment: AttachedText?,
    attachmentError: String?,
    currentSourceLabel: String?,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onAttach: () -> Unit,
    onClearAttachment: () -> Unit,
    onClearSource: () -> Unit,
    onApplyPromptTemplate: (PromptTemplate) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = ReProbeColors.Steel,
        contentColor = ReProbeColors.TextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            if (currentSourceLabel != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = ReProbeColors.Charcoal,
                        border = BorderStroke(1.dp, ReProbeColors.Crimson.copy(alpha = 0.6f)),
                    ) {
                        Text(
                            text = inferenceSourceChip(currentSourceLabel),
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    TextButton(
                        onClick = onClearSource,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("CLEAR", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                    }
                }
                val suggestions = sourceFollowUpSuggestions(currentSourceLabel)
                if (suggestions.isNotEmpty() && !isStreaming) {
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        suggestions.forEach { suggestion ->
                            OutlinedButton(
                                onClick = { onApplyPromptTemplate(suggestion) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = suggestion.title,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.TextPrimary,
                                )
                            }
                        }
                    }
                }
            }
            if (!isStreaming && hasMessages && currentSourceLabel == null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QUICK_PROMPT_TEMPLATES.forEach { template ->
                        OutlinedButton(
                            onClick = { onApplyPromptTemplate(template) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = template.title,
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.TextPrimary,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            if (pendingAttachment != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Attached: ${pendingAttachment.name} (${pendingAttachment.byteSize} bytes)",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(
                        onClick = onClearAttachment,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("REMOVE", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Danger)
                    }
                }
            }
            if (attachmentError != null) {
                Text(
                    text = attachmentError,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Danger,
                )
                Spacer(Modifier.height(4.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
                TextButton(
                    onClick = onAttach,
                    enabled = !isStreaming,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                ) {
                    Text("ATTACH", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = onInputChange,
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            text = "Ask the local model…",
                            style = MaterialTheme.typography.bodySmall,
                            color = ReProbeColors.TextSecondary,
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend() }),
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = if (isStreaming) onStop else onSend,
                    enabled = isStreaming || input.isNotBlank() || pendingAttachment != null,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = if (isStreaming) "STOP" else "SEND",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun ContextDialog(
    state: InferenceUiState,
    onDismiss: () -> Unit,
    onTogglePinned: (Long) -> Unit,
    onRemoveFromContext: (Long) -> Unit,
    onRestoreToContext: (Long) -> Unit,
) {
    val plan = remember(
        state.messages,
        state.effectiveSystemPrompt,
        state.selectedModel,
        state.pinnedMessageIds,
        state.excludedMessageIds,
    ) {
        buildContextPlan(
            uiMessages = state.messages,
            systemPrompt = state.effectiveSystemPrompt,
            model = state.selectedModel,
            pinnedMessageIds = state.pinnedMessageIds,
            excludedMessageIds = state.excludedMessageIds,
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = "CONTEXT WINDOW", style = MaterialTheme.typography.titleMedium)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "Included ${plan.includedTokens} / ${plan.budgetTokens} budget tokens (model ${plan.contextLimitTokens})",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Pinned messages survive trimming. Remove-from-context keeps the bubble visible but omits it from requests.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(8.dp))
                if (plan.entries.isEmpty()) {
                    Text(
                        text = "No messages yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                plan.entries.forEach { entry ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = ReProbeColors.Charcoal,
                        border = BorderStroke(1.dp, ReProbeColors.Border),
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = entry.role.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (entry.role == ChatRole.USER) ReProbeColors.Crimson else ReProbeColors.Online,
                                )
                                Spacer(Modifier.weight(1f))
                                val status = when {
                                    entry.excluded -> "EXCLUDED"
                                    !entry.included -> "TRIMMED"
                                    entry.pinned -> "PINNED · INCLUDED"
                                    else -> "INCLUDED"
                                }
                                Text(
                                    text = status,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when {
                                        entry.excluded -> ReProbeColors.Danger
                                        !entry.included -> ReProbeColors.Warning
                                        else -> ReProbeColors.Online
                                    },
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = entry.preview,
                                style = MaterialTheme.typography.bodySmall,
                                color = ReProbeColors.TextPrimary,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = { onTogglePinned(entry.messageId) },
                                    enabled = !state.isStreaming && !entry.excluded,
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                ) {
                                    Text(
                                        text = if (entry.pinned) "UNPIN" else "PIN",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ReProbeColors.TextSecondary,
                                    )
                                }
                                if (entry.excluded) {
                                    TextButton(
                                        onClick = { onRestoreToContext(entry.messageId) },
                                        enabled = !state.isStreaming,
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text(
                                            text = "RESTORE",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ReProbeColors.Crimson,
                                        )
                                    }
                                } else {
                                    TextButton(
                                        onClick = { onRemoveFromContext(entry.messageId) },
                                        enabled = !state.isStreaming,
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text(
                                            text = "REMOVE",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ReProbeColors.Danger,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("CLOSE", style = MaterialTheme.typography.labelMedium)
            }
        },
    )
}

@Composable
private fun SystemPromptDialog(
    state: InferenceUiState,
    onSelectPreset: (String) -> Unit,
    onCustomChange: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = "SYSTEM PROMPT", style = MaterialTheme.typography.titleMedium)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "PRESET",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
                Spacer(Modifier.height(6.dp))
                SYSTEM_PROMPT_PRESETS.forEach { preset ->
                    val selected = state.systemPromptPresetId == preset.id
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clickable { onSelectPreset(preset.id) },
                        shape = RoundedCornerShape(6.dp),
                        color = if (selected) ReProbeColors.Crimson else ReProbeColors.Charcoal,
                        border = BorderStroke(1.dp, if (selected) ReProbeColors.Crimson else ReProbeColors.Border),
                    ) {
                        Text(
                            text = preset.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) Color.White else ReProbeColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "CUSTOM INSTRUCTION (OPTIONAL)",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "When non-empty, the custom instruction overrides the selected preset for this session.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = state.customSystemPrompt,
                    onValueChange = onCustomChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            text = "Optional custom system instruction…",
                            style = MaterialTheme.typography.bodySmall,
                            color = ReProbeColors.TextSecondary,
                        )
                    },
                    textStyle = MaterialTheme.typography.bodySmall,
                    minLines = 2,
                    maxLines = 5,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Effective: ${state.effectiveSystemPrompt}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("CLOSE", style = MaterialTheme.typography.labelMedium)
            }
        },
    )
}

@Composable
private fun HistoryDialog(
    state: InferenceUiState,
    onDismiss: () -> Unit,
    onSaveCurrent: () -> Unit,
    onLoadSession: (String) -> Unit,
    onRenameSession: (String, String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismissNotice: () -> Unit,
) {
    var confirmClearAll by remember { mutableStateOf(false) }
    var renamingSessionId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    val formatter = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = "CONVERSATION HISTORY", style = MaterialTheme.typography.titleMedium)
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "Local history only — conversations are stored in app-private storage on this device and are never uploaded.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Current: ${state.currentSessionTitle}",
                    style = MaterialTheme.typography.labelMedium,
                    color = ReProbeColors.TextPrimary,
                )
                if (state.historyNotice != null) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = state.historyNotice,
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onDismissNotice,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text("DISMISS", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = onSaveCurrent,
                        enabled = state.messages.isNotEmpty() && !state.isStreaming,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("SAVE CURRENT", style = MaterialTheme.typography.labelSmall)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = { confirmClearAll = true },
                        enabled = state.sessionHistory.isNotEmpty() && !state.isStreaming,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("CLEAR ALL", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Danger)
                    }
                }
                if (confirmClearAll) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = ReProbeColors.Charcoal,
                        border = BorderStroke(1.dp, ReProbeColors.Danger.copy(alpha = 0.6f)),
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Text(
                                text = "Clear all saved sessions and reset the current transcript? This cannot be undone.",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.TextPrimary,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = {
                                        onClearAll()
                                        confirmClearAll = false
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                ) {
                                    Text("CONFIRM CLEAR", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Danger)
                                }
                                TextButton(
                                    onClick = { confirmClearAll = false },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                ) {
                                    Text("CANCEL", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                if (state.sessionHistory.isEmpty()) {
                    Text(
                        text = "No saved sessions yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                } else {
                    state.sessionHistory.forEach { session ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            shape = RoundedCornerShape(6.dp),
                            color = ReProbeColors.Charcoal,
                            border = BorderStroke(1.dp, ReProbeColors.Border),
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = session.title,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ReProbeColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (session.id == state.currentSessionId) {
                                        Text(
                                            text = "CURRENT",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ReProbeColors.Crimson,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                val meta = buildList {
                                    add(formatter.format(Date(session.updatedAt)))
                                    add("${session.messageCount} messages")
                                    session.providerLabel?.takeIf { it.isNotBlank() }?.let { add(it) }
                                    session.selectedModelId?.takeIf { it.isNotBlank() }?.let { add(it) }
                                }.joinToString(" · ")
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.TextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (session.preview.isNotBlank()) {
                                    Text(
                                        text = session.preview,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ReProbeColors.TextSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (renamingSessionId == session.id) {
                                    Spacer(Modifier.height(4.dp))
                                    OutlinedTextField(
                                        value = renameText,
                                        onValueChange = { renameText = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodySmall,
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(
                                            onClick = {
                                                val trimmed = renameText.trim()
                                                if (trimmed.isNotEmpty()) {
                                                    onRenameSession(session.id, trimmed)
                                                    renamingSessionId = null
                                                }
                                            },
                                            enabled = renameText.isNotBlank(),
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        ) {
                                            Text("SAVE NAME", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Crimson)
                                        }
                                        TextButton(
                                            onClick = { renamingSessionId = null },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        ) {
                                            Text("CANCEL", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                                        }
                                    }
                                } else {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(
                                            onClick = { onLoadSession(session.id) },
                                            enabled = !state.isStreaming,
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        ) {
                                            Text("LOAD", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Crimson)
                                        }
                                        TextButton(
                                            onClick = {
                                                renamingSessionId = session.id
                                                renameText = session.title
                                            },
                                            enabled = !state.isStreaming,
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        ) {
                                            Text("RENAME", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.TextSecondary)
                                        }
                                        Spacer(Modifier.weight(1f))
                                        TextButton(
                                            onClick = { onDeleteSession(session.id) },
                                            enabled = !state.isStreaming,
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        ) {
                                            Text("DELETE", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Danger)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("CLOSE", style = MaterialTheme.typography.labelMedium)
            }
        },
    )
}

internal sealed interface AttachmentReadResult {
    data class Success(val name: String, val bytes: ByteArray) : AttachmentReadResult
    data class Failure(val message: String) : AttachmentReadResult
}

internal fun readAttachment(context: Context, uri: Uri): AttachmentReadResult {
    var queriedName: String? = null
    var declaredSize: Long? = null
    try {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) {
                    queriedName = cursor.getString(nameIndex)
                }
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    declaredSize = cursor.getLong(sizeIndex).takeIf { it >= 0L }
                }
            }
        }
    } catch (_: Throwable) {
    }
    val name = queriedName?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "attachment.txt"
    declaredSize?.takeIf { it > MAX_ATTACHMENT_BYTES }?.let { size ->
        return AttachmentReadResult.Failure(attachmentTooLargeMessage(size, MAX_ATTACHMENT_BYTES))
    }
    var exceededLimit = false
    val bytes = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_ATTACHMENT_BYTES) {
                    exceededLimit = true
                    break
                }
                output.write(buffer, 0, read)
            }
            if (exceededLimit) null else output.toByteArray()
        }
    }.getOrNull()
    if (exceededLimit) {
        return AttachmentReadResult.Failure(attachmentTooLargeMessage(sizeBytes = null, maxBytes = MAX_ATTACHMENT_BYTES))
    }
    if (bytes == null) {
        return AttachmentReadResult.Failure("Unable to read attachment.")
    }
    return AttachmentReadResult.Success(sanitizeAttachmentName(name), bytes)
}

private fun LazyListState.isAtBottom(): Boolean {
    val layout = layoutInfo
    if (layout.totalItemsCount == 0) return true
    val lastVisible = layout.visibleItemsInfo.lastOrNull() ?: return false
    return lastVisible.index == layout.totalItemsCount - 1 &&
        lastVisible.offset + lastVisible.size <= layout.viewportEndOffset + 1
}

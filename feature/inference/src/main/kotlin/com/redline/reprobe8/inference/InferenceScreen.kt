package com.redline.reprobe8.inference

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.redline.reprobe8.llm.DEFAULT_MAX_TOKENS
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.ModelLoadStatus
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.llm.isGeminiNano
import com.redline.reprobe8.plugin.theme.ReProbeColors
import kotlin.math.roundToInt

@Composable
fun InferenceScreen(
    client: LlmClientApi,
    initialPrompt: String? = null,
    onPromptConsumed: () -> Unit = {},
    onSendToInference: (String) -> Unit = {},
    viewModel: InferenceViewModel = viewModel(
        key = "inference-${client.hashCode()}",
        factory = InferenceViewModel.factory(client),
    ),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val providerInfo by remember(client) { client.providerInfoFlow() }.collectAsStateWithLifecycle(
        initialValue = client.providerInfo,
    )
    val serverStatus by remember(client) { client.healthFlow() }.collectAsStateWithLifecycle(
        initialValue = ServerStatus.OFFLINE,
    )

    LaunchedEffect(initialPrompt) {
        if (!initialPrompt.isNullOrBlank()) {
            viewModel.consumeInitialPrompt(initialPrompt)
            onPromptConsumed()
        }
    }

    val listState = rememberLazyListState()
    val lastMessage = state.messages.lastOrNull()
    var autoFollow by remember { mutableStateOf(true) }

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

    LaunchedEffect(
        state.messages.size,
        lastMessage?.content?.length,
        lastMessage?.reasoning?.length,
        autoFollow,
    ) {
        if (autoFollow && !listState.isScrollInProgress && state.messages.isNotEmpty()) {
            listState.scrollToItem(
                index = state.messages.lastIndex,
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
        )

        Box(modifier = Modifier.weight(1f)) {
            if (state.messages.isEmpty()) {
                EmptyChatState(
                    state = state,
                    providerInfo = providerInfo,
                    serverStatus = serverStatus,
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
                    items(state.messages, key = { it.id }) { message ->
                        MessageBubble(
                            message = message,
                            isStreaming = state.isStreaming && message.id == lastMessage?.id,
                            loadingModelId = if (message.id == lastMessage?.id) state.loadingModelId else null,
                            onRetryTruncated = { viewModel.retryTruncated() },
                        )
                    }
                }
            }
        }

        Composer(
            input = state.input,
            isStreaming = state.isStreaming,
            onInputChange = viewModel::updateInput,
            onSend = { viewModel.sendMessage() },
            onStop = viewModel::stopGeneration,
        )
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
) {
    val readiness = inferenceReadiness(providerInfo, serverStatus)
    Column(
        modifier = Modifier
            .fillMaxSize()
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
    }
}

@Composable
private fun MessageBubble(
    message: ChatUiMessage,
    isStreaming: Boolean,
    loadingModelId: String?,
    onRetryTruncated: () -> Unit,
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
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ReProbeColors.TextPrimary,
                    )
                    return@Column
                }

                if (loadingModelId != null) {
                    Text(
                        text = "Loading $loadingModelId...",
                        style = MaterialTheme.typography.labelMedium,
                        color = ReProbeColors.Warning,
                    )
                }

                if (message.reasoning.isNotEmpty()) {
                    Spacer(Modifier.height(if (loadingModelId != null) 8.dp else 0.dp))
                    ThinkingBlock(
                        reasoning = message.reasoning,
                        streaming = isStreaming && message.content.isEmpty(),
                    )
                }

                if (message.content.isNotEmpty()) {
                    if (message.reasoning.isNotEmpty()) Spacer(Modifier.height(8.dp))
                    Text(
                        text = message.content + if (isStreaming) "▌" else "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ReProbeColors.TextPrimary,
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
        }
    }
}

@Composable
private fun ThinkingBlock(
    reasoning: String,
    streaming: Boolean,
) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, ReProbeColors.Border, RoundedCornerShape(6.dp))
            .background(ReProbeColors.Charcoal, RoundedCornerShape(6.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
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
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = ReProbeColors.Steel,
        contentColor = ReProbeColors.TextPrimary,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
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
                enabled = isStreaming || input.isNotBlank(),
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

private fun LazyListState.isAtBottom(): Boolean {
    val layout = layoutInfo
    if (layout.totalItemsCount == 0) return true
    val lastVisible = layout.visibleItemsInfo.lastOrNull() ?: return false
    return lastVisible.index == layout.totalItemsCount - 1 &&
        lastVisible.offset + lastVisible.size <= layout.viewportEndOffset + 1
}

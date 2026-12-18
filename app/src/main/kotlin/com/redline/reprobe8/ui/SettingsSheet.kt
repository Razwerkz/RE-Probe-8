package com.redline.reprobe8.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.llm.LlmProviderMode
import com.redline.reprobe8.nano.NanoFeatureStatus
import com.redline.reprobe8.nano.NanoModelState
import com.redline.reprobe8.llmBaseUrlValidationError
import com.redline.reprobe8.normalizeLlmBaseUrl
import com.redline.reprobe8.plugin.theme.ReProbeColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    currentBaseUrl: String,
    providerMode: LlmProviderMode,
    effectiveProviderLabel: String,
    nanoState: NanoModelState,
    onSelectProviderMode: (LlmProviderMode) -> Unit,
    onDownloadNano: () -> Unit,
    onRefreshNano: () -> Unit,
    tetherRunning: Boolean,
    tetherToggleInProgress: Boolean = false,
    tetherError: String? = null,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onToggleTethering: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by remember(currentBaseUrl) { mutableStateOf(currentBaseUrl) }
    var error by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ReProbeColors.Steel,
        contentColor = ReProbeColors.TextPrimary,
        scrimColor = Color.Black.copy(alpha = 0.6f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = "SETTINGS // ON-DEVICE MODEL",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Crimson,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "LLM provider",
                style = MaterialTheme.typography.titleMedium,
                color = ReProbeColors.TextPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Auto prefers Gemini Nano through AICore when available, otherwise llama.cpp in Termux. Explicit modes never silently switch providers.",
                style = MaterialTheme.typography.bodySmall,
                color = ReProbeColors.TextSecondary,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ProviderChip(
                    text = "AUTO",
                    selected = providerMode == LlmProviderMode.AUTO,
                    onClick = { onSelectProviderMode(LlmProviderMode.AUTO) },
                    modifier = Modifier.weight(1f),
                )
                ProviderChip(
                    text = "GEMINI NANO",
                    selected = providerMode == LlmProviderMode.GEMINI_NANO,
                    onClick = { onSelectProviderMode(LlmProviderMode.GEMINI_NANO) },
                    modifier = Modifier.weight(1f),
                )
                ProviderChip(
                    text = "LOCAL SERVER",
                    selected = providerMode == LlmProviderMode.LOCAL_SERVER,
                    onClick = { onSelectProviderMode(LlmProviderMode.LOCAL_SERVER) },
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Effective: $effectiveProviderLabel",
                style = MaterialTheme.typography.labelMedium,
                color = ReProbeColors.TextPrimary,
            )
            Spacer(Modifier.height(10.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Charcoal,
                border = BorderStroke(1.dp, ReProbeColors.Border),
            ) {
                Column(modifier = Modifier.padding(11.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "GEMINI NANO // ${nanoStatusLabel(nanoState)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = "${nanoState.tokenLimit} tokens",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextSecondary,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Model: ${nanoState.baseModelName ?: "unknown"} · tool calling: " +
                            if (nanoState.toolCallingSupported) "AVAILABLE" else "NOT AVAILABLE",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (nanoState.toolCallingSupported) ReProbeColors.Online else ReProbeColors.Warning,
                    )
                    if (nanoState.downloading) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = downloadProgressLabel(nanoState),
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }
                    if (nanoState.error != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = nanoState.error ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Danger,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onRefreshNano, enabled = !nanoState.downloading) {
                            Text(
                                text = "REFRESH",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.TextSecondary,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (nanoState.status == NanoFeatureStatus.DOWNLOADABLE && !nanoState.downloading) {
                            Button(onClick = onDownloadNano) {
                                Text(
                                    text = "DOWNLOAD GEMINI NANO",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Gemini Nano runs through Android AICore and is downloaded/updated by the system; RE Probe 8 never stores model files. Function calling is experimental and requires Gemini Nano 4.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )

            Spacer(Modifier.height(20.dp))
            Text(
                text = "LOCAL SERVER // LLAMA.CPP",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Crimson,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Local server base URL",
                style = MaterialTheme.typography.titleMedium,
                color = ReProbeColors.TextPrimary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Points at an OpenAI-compatible llama.cpp server. The default is loopback inside Termux; remote HTTPS endpoints are also allowed, in which case prompts leave the device. RE Probe 8 never starts, stops or manages Termux and never reads GGUF files.",
                style = MaterialTheme.typography.bodySmall,
                color = ReProbeColors.TextSecondary,
            )
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { value ->
                    text = value
                    error = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Base URL", style = MaterialTheme.typography.labelMedium) },
                singleLine = true,
                isError = error != null,
                supportingText = {
                    Text(
                        text = error ?: "Default: $DEFAULT_LLM_BASE_URL",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (error != null) ReProbeColors.Danger else ReProbeColors.TextSecondary,
                    )
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
            )
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                TextButton(
                    onClick = {
                        text = DEFAULT_LLM_BASE_URL
                        error = null
                    },
                ) {
                    Text(
                        text = "RESET DEFAULT",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = {
                        val validationError = llmBaseUrlValidationError(text)
                        if (validationError != null) {
                            error = validationError
                        } else {
                            onSave(normalizeLlmBaseUrl(text))
                        }
                    },
                ) {
                    Text(
                        text = "SAVE",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Cleartext HTTP is permitted only for 127.0.0.1, localhost and ::1. Health checks poll every 5 seconds while the app is foregrounded.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )

            Spacer(Modifier.height(20.dp))
            Text(
                text = "PC TETHERING // LOOPBACK BRIDGE",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Crimson,
            )
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (tetherRunning) "RUNNING on 127.0.0.1:8090" else "STOPPED",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (tetherRunning) ReProbeColors.Online else ReProbeColors.TextSecondary,
                    )
                    Text(
                        text = "Loopback only; reachable from a PC through adb forward.",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                Spacer(Modifier.padding(horizontal = 4.dp))
                Button(onClick = onToggleTethering, enabled = !tetherToggleInProgress) {
                    Text(
                        text = when {
                            tetherToggleInProgress -> "…"
                            tetherRunning -> "STOP"
                            else -> "START"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                }
            }
            if (tetherError != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = tetherError,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Danger,
                )
            }
            Spacer(Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(6.dp),
                color = ReProbeColors.Charcoal,
                border = BorderStroke(1.dp, ReProbeColors.Border),
            ) {
                Text(
                    text = "On your PC:\nadb forward tcp:8090 tcp:8090\ncurl http://127.0.0.1:8090/health\ncurl http://127.0.0.1:8090/snapshot",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 16.sp,
                    ),
                    color = ReProbeColors.TextSecondary,
                    modifier = Modifier.padding(10.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "/snapshot returns the current compact Self-Diagnosis ProbeReport JSON. No LAN interface is bound.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun ProviderChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(6.dp),
        color = if (selected) ReProbeColors.Crimson else ReProbeColors.Charcoal,
        border = BorderStroke(1.dp, if (selected) ReProbeColors.Crimson else ReProbeColors.Border),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) Color.White else ReProbeColors.TextSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 9.dp),
        )
    }
}

private fun nanoStatusLabel(state: NanoModelState): String = when {
    state.downloading -> "DOWNLOADING"
    state.status == NanoFeatureStatus.AVAILABLE -> "AVAILABLE"
    state.status == NanoFeatureStatus.DOWNLOADABLE -> "DOWNLOADABLE"
    state.status == NanoFeatureStatus.DOWNLOADING -> "DOWNLOADING"
    else -> "UNAVAILABLE"
}

private fun downloadProgressLabel(state: NanoModelState): String {
    val downloaded = state.downloadedBytes ?: 0L
    val total = state.totalBytes ?: 0L
    return if (total > 0L) {
        val percent = ((downloaded * 100L) / total).coerceIn(0L, 100L)
        "Downloading $percent% ($downloaded / $total bytes)"
    } else {
        "Downloading… ($downloaded bytes)"
    }
}

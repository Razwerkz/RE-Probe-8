package com.redline.reprobe8.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.isGeminiNano
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin
import com.redline.reprobe8.plugin.SafetyMode
import com.redline.reprobe8.safetyModeLabel
import com.redline.reprobe8.llmStatusBanner
import com.redline.reprobe8.llmProviderPrefix
import com.redline.reprobe8.plugin.theme.ReProbeColors

@Composable
fun HomeGridScreen(
    plugins: List<ProbePlugin>,
    serverStatus: ServerStatus,
    safetyMode: SafetyMode,
    llmBaseUrl: String,
    llmProviderInfo: LlmProviderInfo,
    isUnfolded: Boolean,
    onOpenSettings: () -> Unit,
    onPluginClick: (ProbeMode) -> Unit,
    onOpenLocker: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReProbeColors.Charcoal)
            .safeDrawingPadding(),
    ) {
        TelemetryTopStrip(
            serverStatus = serverStatus,
            safetyMode = safetyMode,
            llmBaseUrl = llmBaseUrl,
            llmProviderInfo = llmProviderInfo,
            isUnfolded = isUnfolded,
            activeCount = plugins.size,
            onOpenSettings = onOpenSettings,
            onOpenLocker = onOpenLocker,
        )

        LazyVerticalGrid(
            columns = GridCells.Fixed(if (isUnfolded) 4 else 2),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(if (isUnfolded) 20.dp else 12.dp),
            horizontalArrangement = Arrangement.spacedBy(if (isUnfolded) 14.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (isUnfolded) 14.dp else 10.dp),
        ) {
            items(plugins, key = { it.mode.name }) { plugin ->
                ModeCard(
                    plugin = plugin,
                    index = plugins.indexOf(plugin) + 1,
                    isUnfolded = isUnfolded,
                    onClick = { onPluginClick(plugin.mode) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(if (isUnfolded) 0.85f else 1.15f),
                )
            }
        }
    }
}

@Composable
private fun TelemetryTopStrip(
    serverStatus: ServerStatus,
    safetyMode: SafetyMode,
    llmBaseUrl: String,
    llmProviderInfo: LlmProviderInfo,
    isUnfolded: Boolean,
    activeCount: Int,
    onOpenSettings: () -> Unit,
    onOpenLocker: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = ReProbeColors.Steel,
        contentColor = ReProbeColors.TextPrimary,
        shadowElevation = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "RE PROBE 8",
                    style = MaterialTheme.typography.labelLarge,
                    color = ReProbeColors.Crimson,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Black,
                )
                Spacer(Modifier.weight(1f))
                SafetyBadge(safetyMode = safetyMode)
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onOpenLocker,
                    border = BorderStroke(1.dp, ReProbeColors.Border),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "LOCKER",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextPrimary,
                    )
                }
                Spacer(Modifier.width(6.dp))
                OutlinedButton(
                    onClick = onOpenSettings,
                    border = BorderStroke(1.dp, ReProbeColors.Border),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "SETTINGS",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextPrimary,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(
                            color = if (serverStatus == ServerStatus.ONLINE) ReProbeColors.Online else ReProbeColors.Warning,
                            shape = CircleShape,
                        ),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = llmProviderPrefix(llmProviderInfo),
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = llmStatusBanner(serverStatus, llmProviderInfo),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (serverStatus == ServerStatus.ONLINE) ReProbeColors.Online else ReProbeColors.Warning,
                )
            }

            if (isUnfolded) {
                TelemetryHeader(
                    serverStatus = serverStatus,
                    safetyMode = safetyMode,
                    llmBaseUrl = llmBaseUrl,
                    llmProviderInfo = llmProviderInfo,
                    activeCount = activeCount,
                )
            }
        }
    }
}

@Composable
private fun SafetyBadge(safetyMode: SafetyMode) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = ReProbeColors.Charcoal,
        border = BorderStroke(1.dp, ReProbeColors.CrimsonDim),
    ) {
        Text(
            text = safetyModeLabel(safetyMode),
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextPrimary,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun TelemetryHeader(
    serverStatus: ServerStatus,
    safetyMode: SafetyMode,
    llmBaseUrl: String,
    llmProviderInfo: LlmProviderInfo,
    activeCount: Int,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ReProbeColors.Charcoal)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (llmProviderInfo.isGeminiNano) {
            TelemetryReadout(
                label = "PROVIDER",
                value = llmProviderInfo.label,
                modifier = Modifier.weight(1.4f),
            )
            TelemetryReadout(
                label = "MODEL",
                value = llmProviderInfo.activeModelId,
                modifier = Modifier.weight(1f),
            )
        } else {
            TelemetryReadout(
                label = "LLM SERVER",
                value = if (serverStatus == ServerStatus.ONLINE) "ONLINE" else "OFFLINE",
                modifier = Modifier.weight(1f),
            )
            TelemetryReadout(
                label = "BASE URL",
                value = llmBaseUrl,
                modifier = Modifier.weight(1.6f),
            )
        }
        TelemetryReadout(
            label = "WORKBENCH",
            value = "8 MODES · $activeCount ACTIVE",
            modifier = Modifier.weight(1.2f),
        )
        TelemetryReadout(
            label = "SAFETY",
            value = safetyModeLabel(safetyMode),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TelemetryReadout(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = ReProbeColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ModeCard(
    plugin: ProbePlugin,
    index: Int,
    isUnfolded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(
            containerColor = ReProbeColors.Steel,
            contentColor = ReProbeColors.TextPrimary,
        ),
        border = BorderStroke(
            width = 1.dp,
            color = ReProbeColors.Crimson.copy(alpha = 0.55f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
        ) {
            Text(
                text = "%02d".format(index),
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
            Spacer(Modifier.height(if (isUnfolded) 10.dp else 7.dp))
            Text(
                text = plugin.mode.label,
                style = MaterialTheme.typography.titleMedium,
                color = ReProbeColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = 10.sp,
                    maxFontSize = 16.sp,
                    stepSize = 1.sp,
                ),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = plugin.summary,
                style = MaterialTheme.typography.bodySmall,
                color = ReProbeColors.TextSecondary,
                maxLines = if (isUnfolded) 5 else 4,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "OPEN MODULE →",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Crimson,
            )
        }
    }
}

@Composable
fun ModeDetailScreen(
    plugin: ProbePlugin,
    isUnfolded: Boolean,
    onBack: () -> Unit,
    onSendToInference: (String) -> Unit,
    onOpenLocker: () -> Unit = {},
    onSendToDockedInference: (String) -> Unit = onSendToInference,
    dockedInferenceContent: (@Composable () -> Unit)? = null,
) {
    BackHandler(onBack = onBack)
    val canDock = isUnfolded && dockedInferenceContent != null
    var dockInference by rememberSaveable(plugin.mode.name) { mutableStateOf(canDock) }
    val showDocked = canDock && dockInference
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ReProbeColors.Charcoal)
            .safeDrawingPadding(),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = ReProbeColors.Steel,
            contentColor = ReProbeColors.TextPrimary,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onBack) {
                    Text(
                        text = "← BACK",
                        style = MaterialTheme.typography.labelMedium,
                        color = ReProbeColors.TextPrimary,
                    )
                }
                Spacer(Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = plugin.mode.label.uppercase(),
                        style = MaterialTheme.typography.labelLarge,
                        color = ReProbeColors.TextPrimary,
                    )
                    if (isUnfolded) {
                        Text(
                            text = plugin.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = ReProbeColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (canDock) {
                    TextButton(onClick = { dockInference = !dockInference }) {
                        Text(
                            text = if (dockInference) "HIDE INFERENCE" else "DOCK INFERENCE",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                    }
                }
                TextButton(onClick = onOpenLocker) {
                    Text(
                        text = "LOCKER",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextPrimary,
                    )
                }
            }
        }
        if (showDocked) {
            Row(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.weight(0.55f).fillMaxHeight()) {
                    plugin.Content(onSendToDockedInference)
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(ReProbeColors.Border),
                )
                Box(modifier = Modifier.weight(0.45f).fillMaxHeight()) {
                    dockedInferenceContent.invoke()
                }
            }
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                plugin.Content(onSendToInference)
            }
        }
    }
}

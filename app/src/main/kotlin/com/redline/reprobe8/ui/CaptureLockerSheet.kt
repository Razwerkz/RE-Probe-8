package com.redline.reprobe8.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redline.reprobe8.diagnostics.CaptureRecord
import com.redline.reprobe8.plugin.CaptureLockerController
import com.redline.reprobe8.plugin.theme.ReProbeColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureLockerSheet(
    controller: CaptureLockerController,
    onDismiss: () -> Unit,
    onOpenInRe: (CaptureRecord) -> Unit,
    onSendToInference: (CaptureRecord) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val records by controller.records.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var modeFilter by rememberSaveable { mutableStateOf<String?>(null) }
    val modes = records.map { it.mode }.distinct().sorted()
    val filtered = records.filter { record ->
        val matchesMode = modeFilter == null || record.mode == modeFilter
        val haystack = buildString {
            append(record.title).append(' ').append(record.mode).append(' ')
            append(record.tags.joinToString(" "))
            record.textPayload?.let { append(' ').append(it.take(200)) }
        }
        matchesMode && (query.isBlank() || haystack.contains(query.trim(), ignoreCase = true))
    }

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
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                text = "CAPTURE LOCKER // ${records.size} SAVED",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Crimson,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("SEARCH CAPTURES", style = MaterialTheme.typography.labelSmall) },
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LockerFilterChip(
                    text = "ALL",
                    selected = modeFilter == null,
                    onClick = { modeFilter = null },
                )
                modes.forEach { mode ->
                    LockerFilterChip(
                        text = mode,
                        selected = modeFilter == mode,
                        onClick = { modeFilter = if (modeFilter == mode) null else mode },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            if (filtered.isEmpty()) {
                Text(
                    text = if (records.isEmpty()) "No saved captures yet." else "No captures match that filter.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ReProbeColors.TextSecondary,
                )
            } else {
                filtered.forEach { record ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        shape = RoundedCornerShape(7.dp),
                        color = ReProbeColors.Charcoal,
                        border = BorderStroke(1.dp, ReProbeColors.Border),
                    ) {
                        Column(modifier = Modifier.padding(9.dp)) {
                            Text(
                                text = record.title,
                                style = MaterialTheme.typography.labelLarge,
                                color = ReProbeColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${record.mode} · ${formatLockerTime(record.createdAtEpochMs)} · ${record.mimeType}",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.TextSecondary,
                            )
                            if (record.tags.isNotEmpty()) {
                                Text(
                                    text = record.tags.joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.Warning,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            record.textPayload?.let { text ->
                                Text(
                                    text = text.lineSequence().firstOrNull()?.take(160).orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ReProbeColors.TextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } ?: record.binaryFileName?.let { name ->
                                Text(
                                    text = "Binary blob: $name",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ReProbeColors.TextSecondary,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                TextButton(onClick = { onOpenInRe(record) }) {
                                    Text("OPEN IN RE", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Crimson)
                                }
                                TextButton(onClick = { onSendToInference(record) }) {
                                    Text("SEND TO INFERENCE", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Crimson)
                                }
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { controller.delete(record.id) }) {
                                    Text("DELETE", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Danger)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LockerFilterChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(5.dp),
        color = if (selected) ReProbeColors.Crimson else ReProbeColors.Charcoal,
        border = BorderStroke(1.dp, if (selected) ReProbeColors.Crimson else ReProbeColors.Border),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) Color.White else ReProbeColors.TextSecondary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
        )
    }
}

private fun formatLockerTime(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochMs))

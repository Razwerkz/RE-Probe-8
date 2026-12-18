package com.redline.reprobe8.bluetooth

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redline.reprobe8.plugin.CaptureRelay
import com.redline.reprobe8.plugin.theme.ReProbeColors
import com.redline.reprobe8.plugin.ui.ProbeStatusPill
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun BleNotifyDialog(
    device: BleScanDevice,
    engine: BleProbeEngine,
    onDismiss: () -> Unit,
    onSendToInference: (String) -> Unit,
) {
    val session = remember(device.address) { engine.openNotifySession(device.address) }
    val state by session.state.collectAsStateWithLifecycle()
    val updates by session.updates.collectAsStateWithLifecycle()
    var actionMessage by remember { mutableStateOf<String?>(null) }
    val displayName = device.name?.takeIf { it.isNotBlank() } ?: device.address

    DisposableEffect(session) {
        onDispose { session.close() }
    }

    fun buildReport(): String {
        val ready = state as? BleNotifyState.Ready
        return buildString {
            appendLine("BLE NOTIFY STREAM")
            appendLine("Device: $displayName")
            appendLine("Address: ${device.address}")
            appendLine("Updates: ${updates.size}")
            if (ready != null) {
                appendLine("Notify characteristics: ${ready.characteristics.size}")
                ready.characteristics.forEach { characteristic ->
                    appendLine(
                        "  ${characteristic.name} · ${characteristic.uuid} · " +
                            if (characteristic.subscribed) "SUBSCRIBED" else "UNSUBSCRIBED",
                    )
                }
            }
            if (updates.isEmpty()) {
                appendLine("No notification values received.")
            } else {
                appendLine("STREAM:")
                updates.forEach { update ->
                    appendLine(
                        "${formatNotifyTime(update.timestampMs)} · " +
                            "${update.characteristicName} (${update.characteristicUuid}) · " +
                            "${update.summary} · HEX ${update.hex.ifBlank { "—" }}",
                    )
                }
            }
        }.trimEnd()
    }

    AlertDialog(
        onDismissRequest = {
            session.close()
            onDismiss()
        },
        title = {
            Text(
                text = "BLE NOTIFY VIEWER",
                style = MaterialTheme.typography.labelLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "$displayName · ${device.address}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProbeStatusPill(
                        text = when (state) {
                            BleNotifyState.Connecting -> "CONNECTING"
                            is BleNotifyState.Ready -> "READY"
                            is BleNotifyState.Error -> "ERROR"
                            BleNotifyState.Closed -> "CLOSED"
                        },
                        color = when (state) {
                            BleNotifyState.Connecting -> ReProbeColors.Warning
                            is BleNotifyState.Ready -> ReProbeColors.Online
                            is BleNotifyState.Error -> ReProbeColors.Danger
                            BleNotifyState.Closed -> ReProbeColors.TextSecondary
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${updates.size} UPDATE${if (updates.size == 1) "" else "S"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                Spacer(Modifier.height(8.dp))
                when (val current = state) {
                    BleNotifyState.Connecting -> Text(
                        text = "Connecting and discovering GATT services…",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )

                    is BleNotifyState.Error -> Text(
                        text = current.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Danger,
                    )

                    BleNotifyState.Closed -> Text(
                        text = "Notification session closed; subscribed CCCDs were disabled.",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )

                    is BleNotifyState.Ready -> {
                        Text(
                            text = "CCCD 0x2902 is written only when you explicitly tap SUBSCRIBE. Closing unsubscribes every active notification and disconnects.",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextSecondary,
                        )
                        Spacer(Modifier.height(8.dp))
                        if (current.characteristics.isEmpty()) {
                            Text(
                                text = "No PROPERTY_NOTIFY characteristics exposed by this device.",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Warning,
                            )
                        } else {
                            current.characteristics.forEach { characteristic ->
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    shape = RoundedCornerShape(6.dp),
                                    color = ReProbeColors.Charcoal,
                                    border = BorderStroke(
                                        1.dp,
                                        if (characteristic.subscribed) {
                                            ReProbeColors.Online
                                        } else {
                                            ReProbeColors.Border
                                        },
                                    ),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = characteristic.name,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = ReProbeColors.TextPrimary,
                                            )
                                            Text(
                                                text = characteristic.uuid,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = ReProbeColors.TextSecondary,
                                                fontSize = 9.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        TextButton(
                                            onClick = {
                                                actionMessage = null
                                                if (characteristic.subscribed) {
                                                    session.unsubscribe(characteristic.uuid)
                                                } else {
                                                    session.subscribe(characteristic.uuid)
                                                }
                                            },
                                        ) {
                                            Text(
                                                text = if (characteristic.subscribed) {
                                                    "UNSUBSCRIBE"
                                                } else {
                                                    "SUBSCRIBE"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (characteristic.subscribed) {
                                                    ReProbeColors.Online
                                                } else {
                                                    ReProbeColors.Crimson
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "STREAM · ${updates.size} UPDATES",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextSecondary,
                        )
                        Spacer(Modifier.height(4.dp))
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 100.dp, max = 220.dp),
                            shape = RoundedCornerShape(6.dp),
                            color = ReProbeColors.Charcoal,
                            border = BorderStroke(1.dp, ReProbeColors.Border),
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                val lines = updates.takeLast(10).map { update ->
                                    "${formatNotifyTime(update.timestampMs)} · " +
                                        "${update.characteristicName} · ${update.summary} · " +
                                        "HEX ${update.hex.ifBlank { "—" }}"
                                }
                                if (lines.isEmpty()) {
                                    Text(
                                        text = "— waiting for notifications —",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            lineHeight = 15.sp,
                                        ),
                                        color = ReProbeColors.TextSecondary,
                                    )
                                } else {
                                    lines.forEach { line ->
                                        Text(
                                            text = line,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                lineHeight = 15.sp,
                                            ),
                                            color = ReProbeColors.TextSecondary,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextButton(
                                enabled = updates.isNotEmpty(),
                                onClick = {
                                    val report = buildReport()
                                    val saved = CaptureRelay.saveText(
                                        mode = "BLUETOOTH",
                                        title = "BLE notify · $displayName",
                                        text = report,
                                        mimeType = "text/plain",
                                        tags = listOf("bluetooth", "notify"),
                                    )
                                    actionMessage = if (saved != null) {
                                        "SAVED TO CAPTURE LOCKER"
                                    } else {
                                        "LOCKER UNAVAILABLE"
                                    }
                                },
                            ) {
                                Text(
                                    text = "SAVE TO LOCKER",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.Crimson,
                                )
                            }
                            TextButton(
                                enabled = updates.isNotEmpty(),
                                onClick = {
                                    val report = buildReport()
                                    session.close()
                                    onSendToInference(report)
                                },
                            ) {
                                Text(
                                    text = "SEND TO INFERENCE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.Crimson,
                                )
                            }
                        }
                    }
                }
                actionMessage?.let { message ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    session.close()
                    onDismiss()
                },
            ) {
                Text("CLOSE", style = MaterialTheme.typography.labelSmall)
            }
        },
    )
}

private fun formatNotifyTime(epochMs: Long): String =
    SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(epochMs))

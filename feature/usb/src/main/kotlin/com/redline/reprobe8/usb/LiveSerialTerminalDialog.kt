package com.redline.reprobe8.usb

import android.hardware.usb.UsbDevice
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redline.reprobe8.plugin.CaptureRelay
import com.redline.reprobe8.plugin.theme.ReProbeColors
import com.redline.reprobe8.plugin.ui.ProbeChoiceChip
import com.redline.reprobe8.plugin.ui.ProbeStatusPill
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_SERIAL_BYTES = 64 * 1024
private const val DISPLAY_TAIL_BYTES = 4096

@Composable
fun LiveSerialTerminalDialog(
    device: UsbDeviceDescriptor,
    engine: UsbProbeEngine,
    findDevice: () -> UsbDevice?,
    onDismiss: () -> Unit,
    onSendToInference: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var baudRate by rememberSaveable(device.deviceId) {
        mutableIntStateOf(UsbSerialDriver.DEFAULT_BAUD_RATE)
    }
    var encodingName by rememberSaveable(device.deviceId) {
        mutableStateOf(TerminalEncoding.ASCII.name)
    }
    val encoding = runCatching { TerminalEncoding.valueOf(encodingName) }
        .getOrDefault(TerminalEncoding.ASCII)
    var terminalBytes by remember { mutableStateOf(ByteArray(0)) }
    var session by remember { mutableStateOf<UsbSerialSession?>(null) }
    var streamJob by remember { mutableStateOf<Job?>(null) }
    var isStreaming by remember { mutableStateOf(false) }
    var isOpening by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("IDLE · RX monitor · TX disabled") }
    var sessionLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var armTx by rememberSaveable(device.deviceId) { mutableStateOf(false) }
    var txPayloadText by rememberSaveable(device.deviceId) { mutableStateOf("") }
    var actionMessage by remember { mutableStateOf<String?>(null) }

    fun closeSessionAsync(active: UsbSerialSession?) {
        if (active == null) return
        CoroutineScope(Dispatchers.IO).launch { active.close() }
    }

    fun stopStreaming(nextStatus: String? = null) {
        streamJob?.cancel()
        streamJob = null
        isOpening = false
        isStreaming = false
        val active = session
        session = null
        closeSessionAsync(active)
        if (nextStatus != null) status = nextStatus
    }

    DisposableEffect(Unit) {
        onDispose {
            streamJob?.cancel()
            val active = session
            session = null
            if (active != null) closeSessionAsync(active)
        }
    }

    fun startStreaming() {
        if (isStreaming || isOpening) return
        val usbDevice = findDevice()
        if (usbDevice == null) {
            status = "DEVICE DETACHED"
            return
        }
        actionMessage = null
        isOpening = true
        status = "OPENING ${baudRate} 8N1…"
        streamJob = scope.launch {
            val result = withContext(NonCancellable) {
                engine.openSerialSession(usbDevice, baudRate)
            }
            if (!isActive) {
                if (result is SerialOpenResult.Ready) result.session.close()
                return@launch
            }
            when (result) {
                is SerialOpenResult.Failure -> {
                    isOpening = false
                    streamJob = null
                    status = "OPEN FAILED // ${result.message}"
                }

                is SerialOpenResult.Ready -> {
                    val opened = result.session
                    session = opened
                    sessionLines = result.summary
                    isOpening = false
                    isStreaming = true
                    status = "LIVE RX · ${opened.baudRate} 8N1 · TX " +
                        if (opened.canWrite) "LOCKED UNTIL ARMED" else "UNAVAILABLE"
                    var idleReads = 0
                    while (isActive && opened.isOpen) {
                        val chunk = withContext(Dispatchers.IO) { opened.read(200) }
                        if (chunk.isNotEmpty()) {
                            idleReads = 0
                            terminalBytes = (terminalBytes + chunk).let { bytes ->
                                if (bytes.size > MAX_SERIAL_BYTES) {
                                    bytes.copyOfRange(bytes.size - MAX_SERIAL_BYTES, bytes.size)
                                } else {
                                    bytes
                                }
                            }
                        } else {
                            idleReads += 1
                            if (idleReads >= 25) {
                                idleReads = 0
                                if (findDevice() == null) {
                                    status = "DEVICE DETACHED · RX STOPPED"
                                    isStreaming = false
                                    streamJob = null
                                    session = null
                                    closeSessionAsync(opened)
                                    break
                                }
                            }
                            delay(20)
                        }
                    }
                }
            }
        }
    }

    val renderedTerminal = remember(terminalBytes, encoding) {
        val tail = if (terminalBytes.size > DISPLAY_TAIL_BYTES) {
            terminalBytes.copyOfRange(terminalBytes.size - DISPLAY_TAIL_BYTES, terminalBytes.size)
        } else {
            terminalBytes
        }
        UsbSerialDriver.formatTerminal(tail, encoding)
    }

    AlertDialog(
        onDismissRequest = {
            stopStreaming()
            onDismiss()
        },
        title = {
            Text(
                text = "LIVE SERIAL TERMINAL",
                style = MaterialTheme.typography.labelLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "${device.displayName} · ${UsbIds.formatVidPid(device.vendorId, device.productId)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProbeStatusPill(
                        text = when {
                            isOpening -> "OPENING"
                            isStreaming -> "LIVE RX"
                            else -> "STOPPED"
                        },
                        color = when {
                            isOpening -> ReProbeColors.Warning
                            isStreaming -> ReProbeColors.Online
                            else -> ReProbeColors.TextSecondary
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "BAUD",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    UsbSerialDriver.SUPPORTED_BAUDS.forEach { baud ->
                        ProbeChoiceChip(
                            text = baud.toString(),
                            selected = baudRate == baud,
                            onClick = {
                                if (!isStreaming && !isOpening) {
                                    baudRate = baud
                                    actionMessage = null
                                }
                            },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "VIEW",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                    TerminalEncoding.entries.forEach { item ->
                        ProbeChoiceChip(
                            text = item.name,
                            selected = encoding == item,
                            onClick = { encodingName = item.name },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = { startStreaming() },
                        enabled = !isStreaming && !isOpening,
                    ) {
                        Text(
                            text = if (isOpening) "OPENING…" else "START",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (!isStreaming && !isOpening) {
                                ReProbeColors.Crimson
                            } else {
                                ReProbeColors.TextSecondary
                            },
                        )
                    }
                    TextButton(
                        onClick = { stopStreaming("STOPPED · ${terminalBytes.size} BYTES CAPTURED") },
                        enabled = isStreaming || isOpening,
                    ) {
                        Text(
                            text = "STOP",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isStreaming || isOpening) {
                                ReProbeColors.Crimson
                            } else {
                                ReProbeColors.TextSecondary
                            },
                        )
                    }
                    TextButton(
                        onClick = {
                            terminalBytes = ByteArray(0)
                            actionMessage = "TERMINAL CLEARED"
                        },
                    ) {
                        Text(
                            text = "CLEAR",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextSecondary,
                        )
                    }
                    Text(
                        text = "${terminalBytes.size} B",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                if (sessionLines.isNotEmpty()) {
                    Text(
                        text = sessionLines.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 220.dp),
                    shape = RoundedCornerShape(6.dp),
                    color = ReProbeColors.Charcoal,
                    border = BorderStroke(1.dp, ReProbeColors.Border),
                ) {
                    Text(
                        text = renderedTerminal.ifEmpty { "— waiting for RX —" },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 15.sp,
                        ),
                        color = ReProbeColors.TextSecondary,
                        modifier = Modifier.padding(9.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(
                        onClick = {
                            val bytes = terminalBytes
                            if (bytes.isEmpty()) {
                                actionMessage = "NOTHING TO SAVE"
                            } else {
                                val saved = CaptureRelay.saveBinary(
                                    mode = "USB",
                                    title = "Serial · ${device.displayName} · $baudRate baud",
                                    bytes = bytes,
                                    fileName = "serial-$baudRate.log",
                                    mimeType = if (encoding == TerminalEncoding.ASCII) {
                                        "text/plain"
                                    } else {
                                        "application/octet-stream"
                                    },
                                    tags = listOf("usb", "serial", "$baudRate-baud"),
                                )
                                actionMessage = if (saved != null) {
                                    "SAVED TO LOCKER · ${bytes.size} BYTES"
                                } else {
                                    "LOCKER UNAVAILABLE"
                                }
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
                        onClick = {
                            val bytes = terminalBytes
                            if (bytes.isEmpty()) {
                                actionMessage = "NOTHING TO SEND"
                            } else {
                                val body = UsbSerialDriver.formatTerminal(bytes, encoding)
                                val prompt = buildString {
                                    appendLine("USB LIVE SERIAL CAPTURE")
                                    appendLine(
                                        "Device: ${device.displayName} " +
                                            "(${UsbIds.formatVidPid(device.vendorId, device.productId)})",
                                    )
                                    appendLine(
                                        "Baud: $baudRate 8N1 · Encoding: ${encoding.name} · Bytes: ${bytes.size}",
                                    )
                                    appendLine("TX: read-only RX monitor unless explicitly armed")
                                    appendLine("DATA:")
                                    append(body)
                                }.trimEnd()
                                onSendToInference(prompt)
                            }
                        },
                    ) {
                        Text(
                            text = "SEND TO INFERENCE",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                    }
                }
                actionMessage?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = armTx,
                        onCheckedChange = {
                            armTx = it
                            actionMessage = if (it) "TX ARMED · MANUAL SEND ENABLED" else "TX LOCKED"
                        },
                        enabled = session?.canWrite == true && isStreaming,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "ARM TX (manual send) · " +
                            if (session?.canWrite == true) "bulk OUT ready" else "no bulk OUT",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                if (armTx && session?.canWrite == true) {
                    OutlinedTextField(
                        value = txPayloadText,
                        onValueChange = { txPayloadText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = {
                            Text("TX HEX PAYLOAD", style = MaterialTheme.typography.labelSmall)
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                    TextButton(
                        onClick = {
                            val active = session ?: return@TextButton
                            RawTransfer.parseHexPayload(txPayloadText).fold(
                                onSuccess = { payload ->
                                    scope.launch {
                                        val sent = withContext(Dispatchers.IO) { active.write(payload) }
                                        actionMessage = if (sent > 0) {
                                            "TX SENT $sent BYTES"
                                        } else {
                                            "TX FAILED OR TIMED OUT"
                                        }
                                    }
                                },
                                onFailure = { error ->
                                    actionMessage = "TX ERROR // ${error.message ?: "Invalid hex payload."}"
                                },
                            )
                        },
                        enabled = txPayloadText.isNotBlank(),
                    ) {
                        Text(
                            text = "SEND TX",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    stopStreaming()
                    onDismiss()
                },
            ) {
                Text("CLOSE", style = MaterialTheme.typography.labelSmall)
            }
        },
    )
}

package com.redline.reprobe8.re

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redline.reprobe8.diagnostics.CaptureRecord
import com.redline.reprobe8.plugin.CaptureRelay
import com.redline.reprobe8.plugin.ReInputRelay
import com.redline.reprobe8.plugin.theme.ReProbeColors
import com.redline.reprobe8.plugin.ui.ProbeChoiceChip
import com.redline.reprobe8.plugin.ui.ProbeSectionTitle
import com.redline.reprobe8.plugin.ui.ProbeStatusPill
import com.redline.reprobe8.rea.McpResult
import com.redline.reprobe8.rea.McpTool
import com.redline.reprobe8.rea.ReaMcpClient
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_FILE_BYTES = 2 * 1024 * 1024
private const val MAX_REA_OUTPUT_CHARS = 12_000
private const val MAX_SPARK_BARS = 128
private const val MAX_DIFF_UI_ROWS = 120

@Composable
fun ReScreen(
    modifier: Modifier = Modifier,
    onSendToInference: (String) -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    var fileName by remember { mutableStateOf<String?>(null) }
    var loadedBytes by remember { mutableStateOf<ByteArray?>(null) }
    var analysis by remember { mutableStateOf<ReAnalysis?>(null) }
    var truncated by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var isReading by remember { mutableStateOf(false) }
    var lockerMessage by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableStateOf("HEX") }
    var calculatorMode by rememberSaveable { mutableStateOf(CalculatorInputMode.ASCII.name) }
    var calculatorText by rememberSaveable { mutableStateOf("") }
    var diffLeft by remember { mutableStateOf<CaptureDiffInput?>(null) }
    var diffRight by remember { mutableStateOf<CaptureDiffInput?>(null) }
    var diffPickerSide by remember { mutableStateOf<String?>(null) }
    var fileDiffSide by remember { mutableStateOf<String?>(null) }
    val captureController = remember { CaptureRelay.controller() }
    val captureRecordsFlow = remember(captureController) {
        captureController?.records ?: MutableStateFlow<List<CaptureRecord>>(emptyList())
    }
    val captureRecords by captureRecordsFlow.collectAsStateWithLifecycle()

    val pendingReInput by ReInputRelay.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingReInput) {
        val pending = pendingReInput ?: return@LaunchedEffect
        ReInputRelay.consume()
        fileName = pending.name
        isReading = true
        error = null
        analysis = null
        loadedBytes = null
        truncated = false
        lockerMessage = null
        try {
            val loaded = withContext(Dispatchers.IO) {
                val wasTruncated = pending.bytes.size > MAX_FILE_BYTES
                val bytes = if (wasTruncated) pending.bytes.copyOf(MAX_FILE_BYTES) else pending.bytes
                Triple(ReEngine.analyze(bytes), bytes, wasTruncated)
            }
            analysis = loaded.first
            loadedBytes = loaded.second
            truncated = loaded.third
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            error = "READ FAILED // ${failure.message ?: failure::class.simpleName}"
            analysis = null
        } finally {
            isReading = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            fileName = displayName(context, uri)
            isReading = true
            error = null
            analysis = null
            loadedBytes = null
            truncated = false
            lockerMessage = null
            scope.launch {
                try {
                    val loaded = withContext(Dispatchers.IO) {
                        val read = readLimited(context.contentResolver.openInputStream(uri), MAX_FILE_BYTES)
                        Triple(ReEngine.analyze(read.first), read.first, read.second)
                    }
                    analysis = loaded.first
                    loadedBytes = loaded.second
                    truncated = loaded.third
                    error = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    error = "READ FAILED // ${failure.message ?: failure::class.simpleName}"
                    analysis = null
                }
                isReading = false
            }
        }
    }

    val diffFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val side = fileDiffSide
        fileDiffSide = null
        if (uri != null && side != null) {
            val label = displayName(context, uri)
            scope.launch {
                try {
                    val bytes = withContext(Dispatchers.IO) {
                        readLimited(context.contentResolver.openInputStream(uri), MAX_FILE_BYTES).first
                    }
                    val input = CaptureDiffInput(label = label, bytes = bytes)
                    if (side == "LEFT") diffLeft = input else diffRight = input
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    error = "DIFF FILE READ FAILED // ${failure.message ?: failure::class.simpleName}"
                }
            }
        }
    }

    fun chooseDiffRecord(side: String, record: CaptureRecord) {
        val controller = captureController ?: return
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { controller.payloadBytes(record) }
            if (bytes == null) {
                error = "CAPTURE PAYLOAD UNAVAILABLE // ${record.title}"
                diffPickerSide = null
                return@launch
            }
            val textHint = record.textPayload != null ||
                record.mimeType.startsWith("text/", ignoreCase = true) ||
                record.mimeType.equals("application/json", ignoreCase = true)
            val input = CaptureDiffInput(
                label = "${record.mode} · ${record.title}",
                bytes = bytes,
                textHint = textHint,
            )
            if (side == "LEFT") diffLeft = input else diffRight = input
            diffPickerSide = null
        }
    }

    var reaEndpoint by rememberSaveable { mutableStateOf("http://127.0.0.1:8080/mcp/rea") }
    var reaArgs by rememberSaveable { mutableStateOf("{}") }
    var reaClient by remember { mutableStateOf<ReaMcpClient?>(null) }
    var reaTools by remember { mutableStateOf<List<McpTool>>(emptyList()) }
    var reaStatus by remember { mutableStateOf("NOT CONNECTED") }
    var reaOutput by remember { mutableStateOf<String?>(null) }
    var reaBusy by remember { mutableStateOf(false) }
    val latestReaClient by rememberUpdatedState(reaClient)

    DisposableEffect(Unit) {
        onDispose {
            latestReaClient?.let { client ->
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    client.disconnect()
                    client.close()
                }
            }
        }
    }

    fun connectRea() {
        if (reaBusy) return
        reaBusy = true
        reaOutput = null
        reaStatus = "CONNECTING…"
        val previous = reaClient
        val client = ReaMcpClient(reaEndpoint.trim())
        scope.launch {
            try {
                previous?.let { old ->
                    withContext(Dispatchers.IO) {
                        old.disconnect()
                        old.close()
                    }
                }
                reaClient = client
                val result = withContext(Dispatchers.IO) { client.connect() }
                when (result) {
                    is McpResult.Success -> {
                        reaTools = result.value
                        reaStatus = "CONNECTED · ${result.value.size} TOOLS"
                    }
                    is McpResult.Failure -> {
                        reaClient = null
                        withContext(NonCancellable + Dispatchers.IO) {
                            client.disconnect()
                            client.close()
                        }
                        reaTools = emptyList()
                        reaStatus = "FAILED"
                        reaOutput = result.message.take(MAX_REA_OUTPUT_CHARS)
                    }
                }
            } catch (cancelled: CancellationException) {
                if (reaClient === client) reaClient = null
                withContext(NonCancellable + Dispatchers.IO) {
                    client.disconnect()
                    client.close()
                }
                throw cancelled
            } finally {
                reaBusy = false
            }
        }
    }

    fun disconnectRea() {
        val client = reaClient ?: return
        if (reaBusy) return
        reaBusy = true
        reaStatus = "DISCONNECTING…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val outcome = client.disconnect()
                client.close()
                outcome
            }
            reaClient = null
            reaTools = emptyList()
            reaStatus = "NOT CONNECTED"
            reaOutput = (result as? McpResult.Failure)?.message
            reaBusy = false
        }
    }

    fun callReaTool(tool: McpTool) {
        val client = reaClient ?: return
        if (reaBusy) return
        reaBusy = true
        reaOutput = "CALLING ${tool.name}…"
        val arguments = reaArgs.ifBlank { "{}" }
        scope.launch {
            val result = withContext(Dispatchers.IO) { client.callTool(tool.name, arguments) }
            val raw = when (result) {
                is McpResult.Success -> result.value
                is McpResult.Failure -> result.message
            }
            if (result is McpResult.Failure && result.message.contains("session expired", ignoreCase = true)) {
                reaClient = null
                withContext(Dispatchers.IO) { client.close() }
                reaTools = emptyList()
                reaStatus = "SESSION EXPIRED · RECONNECT"
            }
            reaOutput = if (raw.length > MAX_REA_OUTPUT_CHARS) {
                raw.take(MAX_REA_OUTPUT_CHARS) + "\n… [truncated ${raw.length - MAX_REA_OUTPUT_CHARS} chars]"
            } else {
                raw
            }
            reaBusy = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ReProbeColors.Charcoal)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "REVERSE-ENGINEERING WORKBENCH",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "Hex / struct teardown + REA bridge",
                    style = MaterialTheme.typography.titleMedium,
                    color = ReProbeColors.TextPrimary,
                )
            }
            ProbeStatusPill("LOCAL / READ-ONLY", ReProbeColors.Online)
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProbeStatusPill("SAF FILE PICKER", ReProbeColors.Crimson)
            ProbeStatusPill("OPTIONAL REA MCP", ReProbeColors.TextSecondary)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Files are read into memory up to 2 MiB and never modified or uploaded. The REA bridge is optional and must be reachable over loopback (for example a local bridge or a PC bridge tunneled with adb reverse).",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextSecondary,
        )

        Spacer(Modifier.height(14.dp))
        Button(
            onClick = { picker.launch(arrayOf("*/*")) },
            enabled = !isReading,
        ) {
            Text(
                text = if (isReading) "READING…" else "OPEN BINARY / FILE",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
            )
        }
        if (error != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = error ?: "",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Danger,
            )
        }

        analysis?.let { current ->
            Spacer(Modifier.height(14.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Steel,
                border = BorderStroke(1.dp, ReProbeColors.Border),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = fileName ?: "selected file",
                        style = MaterialTheme.typography.titleMedium,
                        color = ReProbeColors.TextPrimary,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "SIZE ${current.size} BYTES${if (truncated) " (TRUNCATED TO 2 MiB)" else ""}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                    Text(
                        text = current.magic?.let { "${it.name} · ${it.description}" } ?: "UNKNOWN MAGIC · generic header teardown",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (current.magic != null) ReProbeColors.Online else ReProbeColors.Warning,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextButton(
                            onClick = {
                                onSendToInference(
                                    buildReAnalysisReport(
                                        fileName = fileName,
                                        analysis = current,
                                        truncated = truncated,
                                    ),
                                )
                            },
                        ) {
                            Text(
                                text = "SEND ANALYSIS TO INFERENCE",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Crimson,
                            )
                        }
                        TextButton(
                            enabled = loadedBytes != null,
                            onClick = {
                                val bytes = loadedBytes ?: return@TextButton
                                val saved = CaptureRelay.saveBinary(
                                    mode = "RE",
                                    title = fileName ?: "RE input",
                                    bytes = bytes,
                                    fileName = fileName?.takeIf { it.isNotBlank() } ?: "re-input.bin",
                                    tags = listOf("re"),
                                )
                                lockerMessage = if (saved != null) {
                                    "SAVED TO CAPTURE LOCKER"
                                } else {
                                    "LOCKER UNAVAILABLE"
                                }
                            },
                        ) {
                            Text(
                                text = "SAVE FILE TO LOCKER",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Warning,
                            )
                        }
                    }
                    lockerMessage?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf("HEX", "STRUCT", "STRINGS", "ENTROPY / HASH", "DIFF").forEach { candidate ->
                ProbeChoiceChip(
                    text = candidate,
                    selected = tab == candidate,
                    onClick = { tab = candidate },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            color = ReProbeColors.Steel,
            border = BorderStroke(1.dp, ReProbeColors.Border),
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                when (tab) {
                    "STRUCT" -> {
                        val current = analysis
                        if (current == null) {
                            Text(
                                text = "Open a file or Capture Locker item to inspect structured teardown.",
                                style = labelMono(),
                                color = ReProbeColors.TextSecondary,
                            )
                        } else {
                            Text(
                                text = "STRUCT TEARDOWN // ${current.structFields.size} FIELDS",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Crimson,
                            )
                            Spacer(Modifier.height(5.dp))
                            if (current.structFields.isEmpty()) {
                                Text("No structured fields parsed.", style = labelMono(), color = ReProbeColors.TextSecondary)
                            } else {
                                current.structFields.forEach { field ->
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "0x%08X  %2d  %-18s = %s",
                                            field.offset,
                                            field.size,
                                            field.name,
                                            field.value,
                                        ),
                                        style = labelMono(),
                                        color = ReProbeColors.TextSecondary,
                                    )
                                }
                            }
                        }
                    }

                    "STRINGS" -> {
                        val current = analysis
                        if (current == null) {
                            Text(
                                text = "Open a file or Capture Locker item to inspect printable strings.",
                                style = labelMono(),
                                color = ReProbeColors.TextSecondary,
                            )
                        } else {
                            Text(
                                text = "ASCII STRINGS // ${current.strings.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Crimson,
                            )
                            Spacer(Modifier.height(5.dp))
                            if (current.strings.isEmpty()) {
                                Text("No printable ASCII strings >= 4 bytes.", style = labelMono(), color = ReProbeColors.TextSecondary)
                            } else {
                                current.strings.forEach { value ->
                                    Text(
                                        text = value,
                                        style = labelMono(),
                                        color = ReProbeColors.TextSecondary,
                                    )
                                }
                            }
                        }
                    }

                    "ENTROPY / HASH" -> {
                        val current = analysis
                        Text(
                            text = "ENTROPY PROFILER",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                        Spacer(Modifier.height(4.dp))
                        if (current == null) {
                            Text(
                                text = "No file loaded. The calculator below works on arbitrary ASCII or hex input.",
                                style = labelMono(),
                                color = ReProbeColors.TextSecondary,
                            )
                        } else {
                            val profile = current.entropy
                            Text(
                                text = String.format(Locale.US, "Overall: %.2f bits/byte", profile.overall) +
                                    if (profile.overallHighEntropy) {
                                        " · HIGH ENTROPY (>= 7.20) · likely compressed/encrypted"
                                    } else {
                                        ""
                                    },
                                style = labelMono(),
                                color = if (profile.overallHighEntropy) {
                                    ReProbeColors.Danger
                                } else {
                                    ReProbeColors.Online
                                },
                            )
                            Text(
                                text = "Blocks: ${profile.blockEntropy.size} · window ${profile.blockSize} B · " +
                                    "high-entropy regions: ${profile.highEntropyBlocks.size}" +
                                    if (profile.hasHighEntropyRegions) {
                                        " · likely compressed/encrypted"
                                    } else {
                                        ""
                                    },
                                style = labelMono(),
                                color = if (profile.hasHighEntropyRegions) {
                                    ReProbeColors.Warning
                                } else {
                                    ReProbeColors.TextSecondary
                                },
                            )
                            Spacer(Modifier.height(6.dp))
                            EntropySparkline(profile)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "HASHES / CRC",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Crimson,
                            )
                            Spacer(Modifier.height(4.dp))
                            digestLines(current.hashes).forEach { line ->
                                Text(
                                    text = line,
                                    style = labelMono(),
                                    color = ReProbeColors.TextSecondary,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "CALCULATOR",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                        Text(
                            text = "Compute MD5, SHA-256, CRC-32, CRC-16/CCITT and CRC-8 from ASCII or hex input.",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextSecondary,
                        )
                        Spacer(Modifier.height(5.dp))
                        val calcMode = runCatching { CalculatorInputMode.valueOf(calculatorMode) }
                            .getOrDefault(CalculatorInputMode.ASCII)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ProbeChoiceChip(
                                text = "ASCII",
                                selected = calcMode == CalculatorInputMode.ASCII,
                                onClick = { calculatorMode = CalculatorInputMode.ASCII.name },
                            )
                            ProbeChoiceChip(
                                text = "HEX",
                                selected = calcMode == CalculatorInputMode.HEX,
                                onClick = { calculatorMode = CalculatorInputMode.HEX.name },
                            )
                        }
                        Spacer(Modifier.height(5.dp))
                        OutlinedTextField(
                            value = calculatorText,
                            onValueChange = { calculatorText = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = {
                                Text(
                                    text = if (calcMode == CalculatorInputMode.ASCII) "ASCII INPUT" else "HEX INPUT",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                        )
                        Spacer(Modifier.height(5.dp))
                        ReAnalysisTools.parseCalculatorInput(calculatorText, calcMode).fold(
                            onSuccess = { bytes ->
                                Text(
                                    text = "BYTES: ${bytes.size}",
                                    style = labelMono(),
                                    color = ReProbeColors.TextSecondary,
                                )
                                digestLines(ReAnalysisTools.hashes(bytes)).forEach { line ->
                                    Text(
                                        text = line,
                                        style = labelMono(),
                                        color = ReProbeColors.TextSecondary,
                                    )
                                }
                            },
                            onFailure = { failure ->
                                Text(
                                    text = "ERROR // ${failure.message ?: "Invalid input"}",
                                    style = labelMono(),
                                    color = ReProbeColors.Danger,
                                )
                            },
                        )
                    }

                    "DIFF" -> {
                        Text(
                            text = "CAPTURE DIFF · SIDE-BY-SIDE",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                        Text(
                            text = "Pick two saved captures from the Capture Locker or two local files. Text payloads compare line-by-line side-by-side; binary payloads compare offset-by-offset.",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextSecondary,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DiffSlotCard(
                                title = "LEFT",
                                input = diffLeft,
                                modifier = Modifier.weight(1f),
                                onPickLocker = {
                                    captureController?.refresh()
                                    diffPickerSide = "LEFT"
                                },
                                onPickFile = {
                                    fileDiffSide = "LEFT"
                                    diffFilePicker.launch(arrayOf("*/*"))
                                },
                            )
                            DiffSlotCard(
                                title = "RIGHT",
                                input = diffRight,
                                modifier = Modifier.weight(1f),
                                onPickLocker = {
                                    captureController?.refresh()
                                    diffPickerSide = "RIGHT"
                                },
                                onPickFile = {
                                    fileDiffSide = "RIGHT"
                                    diffFilePicker.launch(arrayOf("*/*"))
                                },
                            )
                        }
                        if (diffLeft != null || diffRight != null) {
                            Spacer(Modifier.height(4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = {
                                        val temp = diffLeft
                                        diffLeft = diffRight
                                        diffRight = temp
                                    },
                                ) {
                                    Text(
                                        text = "SWAP SIDES",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ReProbeColors.Crimson,
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        diffLeft = null
                                        diffRight = null
                                    },
                                ) {
                                    Text(
                                        text = "CLEAR DIFF",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ReProbeColors.TextSecondary,
                                    )
                                }
                            }
                        }
                        val leftInput = diffLeft
                        val rightInput = diffRight
                        if (leftInput == null || rightInput == null) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Select both LEFT and RIGHT inputs to compute a diff.",
                                style = labelMono(),
                                color = ReProbeColors.TextSecondary,
                            )
                        } else {
                            val result = remember(leftInput, rightInput) {
                                CaptureDiff.compute(leftInput, rightInput)
                            }
                            val report = remember(leftInput, rightInput, result) {
                                CaptureDiff.formatReport(leftInput, rightInput, result)
                            }
                            Spacer(Modifier.height(8.dp))
                            val summary = when (result) {
                                is CaptureDiffResult.Text ->
                                    "TEXT · +${result.diff.addedLines} -${result.diff.removedLines} · " +
                                        "rows ${result.diff.rows.size}" +
                                        if (result.diff.truncated) " · truncated" else ""

                                is CaptureDiffResult.Bytes ->
                                    "BINARY · differing offsets ${result.diff.totalDifferingOffsets} · " +
                                        "left ${result.diff.leftSize} B · right ${result.diff.rightSize} B" +
                                        if (result.diff.truncated) " · truncated" else ""
                            }
                            Text(
                                text = "DIFF RESULT · $summary",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Crimson,
                            )
                            Spacer(Modifier.height(4.dp))
                            Button(onClick = { onSendToInference(report) }) {
                                Text(
                                    text = "SEND DIFF TO INFERENCE",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(6.dp),
                                color = ReProbeColors.Charcoal,
                                border = BorderStroke(1.dp, ReProbeColors.Border),
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    when (result) {
                                        is CaptureDiffResult.Text -> {
                                            if (result.diff.rows.isEmpty()) {
                                                Text(
                                                    text = "No lines to compare.",
                                                    style = labelMono(),
                                                    color = ReProbeColors.TextSecondary,
                                                )
                                            } else {
                                                result.diff.rows.take(MAX_DIFF_UI_ROWS).forEach { row ->
                                                    val color = when (row.kind) {
                                                        DiffKind.EQUAL -> ReProbeColors.TextSecondary
                                                        DiffKind.CHANGED -> ReProbeColors.Warning
                                                        DiffKind.LEFT_ONLY -> ReProbeColors.Danger
                                                        DiffKind.RIGHT_ONLY -> ReProbeColors.Online
                                                    }
                                                    val marker = lineMarker(row.kind)
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalAlignment = Alignment.Top,
                                                    ) {
                                                        Text(
                                                            text = "$marker" +
                                                                (row.leftLineNumber?.let { " $it: " } ?: " —: ") +
                                                                (row.leftText ?: ""),
                                                            style = labelMono(),
                                                            color = color,
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                        Spacer(Modifier.width(6.dp))
                                                        Text(
                                                            text = "$marker" +
                                                                (row.rightLineNumber?.let { " $it: " } ?: " —: ") +
                                                                (row.rightText ?: ""),
                                                            style = labelMono(),
                                                            color = color,
                                                            modifier = Modifier.weight(1f),
                                                        )
                                                    }
                                                }
                                                if (result.diff.rows.size > MAX_DIFF_UI_ROWS) {
                                                    Text(
                                                        text = "… showing first $MAX_DIFF_UI_ROWS of ${result.diff.rows.size} rows",
                                                        style = labelMono(),
                                                        color = ReProbeColors.TextSecondary,
                                                    )
                                                }
                                            }
                                        }

                                        is CaptureDiffResult.Bytes -> {
                                            if (result.diff.rows.isEmpty()) {
                                                Text(
                                                    text = "No byte differences.",
                                                    style = labelMono(),
                                                    color = ReProbeColors.TextSecondary,
                                                )
                                            } else {
                                                result.diff.rows.take(MAX_DIFF_UI_ROWS).forEach { row ->
                                                    val color = when (row.kind) {
                                                        DiffKind.EQUAL -> ReProbeColors.TextSecondary
                                                        DiffKind.CHANGED -> ReProbeColors.Warning
                                                        DiffKind.LEFT_ONLY -> ReProbeColors.Danger
                                                        DiffKind.RIGHT_ONLY -> ReProbeColors.Online
                                                    }
                                                    Text(
                                                        text = String.format(
                                                            Locale.US,
                                                            "0x%08X  L %-4s (%s)  R %-4s (%s)",
                                                            row.offset,
                                                            row.leftHex ?: "--",
                                                            row.leftAscii ?: ".",
                                                            row.rightHex ?: "--",
                                                            row.rightAscii ?: ".",
                                                        ),
                                                        style = labelMono(),
                                                        color = color,
                                                    )
                                                }
                                                if (result.diff.rows.size > MAX_DIFF_UI_ROWS) {
                                                    Text(
                                                        text = "… showing first $MAX_DIFF_UI_ROWS of ${result.diff.rows.size} differing offsets",
                                                        style = labelMono(),
                                                        color = ReProbeColors.TextSecondary,
                                                    )
                                                }
                                                if (result.diff.truncated) {
                                                    Text(
                                                        text = "Diff rows capped at ${CaptureDiff.MAX_BYTE_DIFF_ROWS}; " +
                                                            "total differing offsets ${result.diff.totalDifferingOffsets}.",
                                                        style = labelMono(),
                                                        color = ReProbeColors.Warning,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        val current = analysis
                        if (current == null) {
                            Text(
                                text = "Open a file or choose an item from the Capture Locker to inspect hex, structs, strings, entropy, hashes, and diffs.",
                                style = labelMono(),
                                color = ReProbeColors.TextSecondary,
                            )
                        } else {
                            Text(
                                text = "HEX DUMP // first ${minOf(current.size, 2048)} bytes",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Crimson,
                            )
                            Spacer(Modifier.height(5.dp))
                            if (current.hexLines.isEmpty()) {
                                Text("File is empty.", style = labelMono(), color = ReProbeColors.TextSecondary)
                            } else {
                                current.hexLines.forEach { line ->
                                    Text(
                                        text = line,
                                        style = labelMono(),
                                        color = ReProbeColors.TextSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        ProbeSectionTitle("REA MCP BRIDGE", if (reaBusy) "BUSY" else "STREAMABLE HTTP")
        OutlinedTextField(
            value = reaEndpoint,
            onValueChange = {
                reaEndpoint = it
                reaStatus = "NOT CONNECTED"
                reaTools = emptyList()
                reaClient?.let { old ->
                    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                        old.disconnect()
                        old.close()
                    }
                }
                reaClient = null
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !reaBusy,
            label = { Text("REA MCP ENDPOINT", style = MaterialTheme.typography.labelSmall) },
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = reaArgs,
            onValueChange = { reaArgs = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("TOOL ARGUMENTS (JSON OBJECT)", style = MaterialTheme.typography.labelSmall) },
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { connectRea() }, enabled = !reaBusy) {
                Text("CONNECT & LIST TOOLS", style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
            if (reaClient != null) {
                TextButton(onClick = { disconnectRea() }, enabled = !reaBusy) {
                    Text("DISCONNECT", style = MaterialTheme.typography.labelSmall, color = ReProbeColors.Crimson)
                }
            }
            Text(
                text = reaStatus,
                style = MaterialTheme.typography.labelSmall,
                color = if (reaStatus.startsWith("CONNECTED")) ReProbeColors.Online else ReProbeColors.TextSecondary,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Requires an external REA MCP bridge reachable over loopback, for example http://127.0.0.1:8080/mcp/rea (local) or a PC-hosted bridge forwarded with adb reverse. Non-loopback URLs are rejected.",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
        if (reaTools.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            reaTools.forEach { tool ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    shape = RoundedCornerShape(6.dp),
                    color = ReProbeColors.Steel,
                    border = BorderStroke(1.dp, ReProbeColors.Border),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tool.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = ReProbeColors.TextPrimary,
                            )
                            if (tool.description.isNotBlank()) {
                                Text(
                                    text = tool.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.TextSecondary,
                                    maxLines = 2,
                                )
                            }
                        }
                        TextButton(onClick = { callReaTool(tool) }, enabled = !reaBusy) {
                            Text(
                                text = "CALL",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Crimson,
                            )
                        }
                    }
                }
            }
        }
        reaOutput?.let { output ->
            Spacer(Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Steel,
                border = BorderStroke(1.dp, ReProbeColors.Border),
            ) {
                Text(
                    text = output,
                    style = labelMono(),
                    color = ReProbeColors.TextSecondary,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }

    diffPickerSide?.let { side ->
        AlertDialog(
            onDismissRequest = { diffPickerSide = null },
            title = {
                Text(
                    text = "SELECT CAPTURE · $side",
                    style = MaterialTheme.typography.labelLarge,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (captureRecords.isEmpty()) {
                        Text(
                            text = "No saved captures. Save a probe result or file to the Capture Locker first.",
                            style = labelMono(),
                            color = ReProbeColors.TextSecondary,
                        )
                    } else {
                        captureRecords.forEach { record ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp)
                                    .clickable { chooseDiffRecord(side, record) },
                                shape = RoundedCornerShape(6.dp),
                                color = ReProbeColors.Charcoal,
                                border = BorderStroke(1.dp, ReProbeColors.Border),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                                ) {
                                    Text(
                                        text = record.title,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ReProbeColors.TextPrimary,
                                        maxLines = 2,
                                    )
                                    Text(
                                        text = "${record.mode} · ${record.mimeType}" +
                                            if (record.tags.isNotEmpty()) {
                                                " · ${record.tags.joinToString(" · ")}"
                                            } else {
                                                ""
                                            },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ReProbeColors.TextSecondary,
                                        maxLines = 2,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { diffPickerSide = null }) {
                    Text("CLOSE", style = MaterialTheme.typography.labelSmall)
                }
            },
        )
    }
}

@Composable
private fun labelMono() = MaterialTheme.typography.labelSmall.copy(
    fontFamily = FontFamily.Monospace,
    lineHeight = 16.sp,
)

@Composable
private fun DiffSlotCard(
    title: String,
    input: CaptureDiffInput?,
    modifier: Modifier = Modifier,
    onPickLocker: () -> Unit,
    onPickFile: () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = ReProbeColors.Charcoal,
        border = BorderStroke(1.dp, if (input != null) ReProbeColors.Crimson else ReProbeColors.Border),
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Crimson,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = input?.label ?: "NOT SELECTED",
                style = MaterialTheme.typography.labelSmall,
                color = if (input != null) ReProbeColors.TextPrimary else ReProbeColors.TextSecondary,
                maxLines = 2,
            )
            input?.let { selected ->
                Text(
                    text = "${selected.bytes.size} BYTES",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = onPickLocker) {
                    Text(
                        text = "LOCKER",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Crimson,
                    )
                }
                TextButton(onClick = onPickFile) {
                    Text(
                        text = "FILE",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                }
            }
        }
    }
}

@Composable
private fun EntropySparkline(
    profile: EntropyProfile,
    modifier: Modifier = Modifier,
) {
    val source = profile.blockEntropy
    if (source.isEmpty()) {
        Text(
            text = "No blocks to chart.",
            style = labelMono(),
            color = ReProbeColors.TextSecondary,
        )
        return
    }
    val blocks = remember(source) {
        if (source.size <= MAX_SPARK_BARS) {
            source
        } else {
            val bucket = (source.size + MAX_SPARK_BARS - 1) / MAX_SPARK_BARS
            source.chunked(bucket).map { chunk -> chunk.maxOrNull() ?: 0.0 }.take(MAX_SPARK_BARS)
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(6.dp),
        color = ReProbeColors.Charcoal,
        border = BorderStroke(1.dp, ReProbeColors.Border),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(6.dp),
        ) {
            val count = blocks.size
            if (count == 0) return@Canvas
            val gap = if (count > 1) 1.dp.toPx() else 0f
            val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1f)
            blocks.forEachIndexed { index, entropy ->
                val fraction = (entropy / 8.0).toFloat().coerceIn(0f, 1f)
                val barHeight = (size.height * fraction).coerceAtLeast(1f)
                val color = if (entropy >= ReAnalysisTools.HIGH_ENTROPY_THRESHOLD) {
                    ReProbeColors.Danger
                } else {
                    ReProbeColors.Crimson
                }
                drawRect(
                    color = color,
                    topLeft = Offset(index * (barWidth + gap), size.height - barHeight),
                    size = Size(barWidth, barHeight),
                )
            }
        }
    }
}

private fun digestLines(hashes: HashDigests): List<String> = listOf(
    "MD5          ${hashes.md5}",
    "SHA-256      ${hashes.sha256}",
    "CRC-32       ${hashes.crc32}",
    "CRC-16/CCITT ${hashes.crc16Ccitt}",
    "CRC-8        ${hashes.crc8}",
)

private fun lineMarker(kind: DiffKind): String = when (kind) {
    DiffKind.EQUAL -> " "
    DiffKind.CHANGED -> "~"
    DiffKind.LEFT_ONLY -> "-"
    DiffKind.RIGHT_ONLY -> "+"
}

private fun buildReAnalysisReport(
    fileName: String?,
    analysis: ReAnalysis,
    truncated: Boolean,
): String = buildString {
    appendLine("RE file analysis: ${fileName ?: "selected file"}")
    appendLine("Size: ${analysis.size} bytes${if (truncated) " (truncated to 2 MiB)" else ""}")
    appendLine("Magic: ${analysis.magic?.let { "${it.name} - ${it.description}" } ?: "unknown"}")
    if (analysis.structFields.isNotEmpty()) {
        appendLine("Struct fields:")
        analysis.structFields.forEach { appendLine("0x${it.offset.toString(16)} ${it.size} ${it.name} = ${it.value}") }
    }
    if (analysis.strings.isNotEmpty()) {
        appendLine("Strings (${analysis.strings.size}):")
        analysis.strings.take(50).forEach { appendLine(it) }
    }
}.trimEnd()

private fun displayName(context: Context, uri: Uri): String {
    val queried = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
    return queried ?: uri.lastPathSegment ?: "selected file"
}

private fun readLimited(input: InputStream?, maxBytes: Int): Pair<ByteArray, Boolean> {
    val stream = input ?: throw IOException("Unable to open the selected file.")
    stream.use {
        val buffer = ByteArray(16 * 1024)
        val collected = java.io.ByteArrayOutputStream()
        var total = 0
        while (total <= maxBytes) {
            val remaining = (maxBytes + 1) - total
            if (remaining <= 0) break
            val read = stream.read(buffer, 0, minOf(buffer.size, remaining))
            if (read < 0) break
            collected.write(buffer, 0, read)
            total += read
        }
        val all = collected.toByteArray()
        return if (all.size > maxBytes) all.copyOf(maxBytes) to true else all to false
    }
}

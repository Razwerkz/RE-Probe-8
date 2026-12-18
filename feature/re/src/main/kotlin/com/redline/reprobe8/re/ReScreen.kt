package com.redline.reprobe8.re

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_FILE_BYTES = 2 * 1024 * 1024
private const val MAX_REA_OUTPUT_CHARS = 12_000

@Composable
fun ReScreen(
    modifier: Modifier = Modifier,
    onSendToInference: (String) -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    var fileName by remember { mutableStateOf<String?>(null) }
    var analysis by remember { mutableStateOf<ReAnalysis?>(null) }
    var truncated by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var isReading by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf("HEX") }

    val pendingReInput by ReInputRelay.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingReInput) {
        val pending = pendingReInput ?: return@LaunchedEffect
        ReInputRelay.consume()
        fileName = pending.name
        isReading = true
        error = null
        analysis = null
        truncated = false
        try {
            val (loadedAnalysis, wasTruncated) = withContext(Dispatchers.IO) {
                val wasTruncated = pending.bytes.size > MAX_FILE_BYTES
                val bytes = if (wasTruncated) pending.bytes.copyOf(MAX_FILE_BYTES) else pending.bytes
                ReEngine.analyze(bytes) to wasTruncated
            }
            analysis = loadedAnalysis
            truncated = wasTruncated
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
            truncated = false
            scope.launch {
                try {
                    val (loadedAnalysis, wasTruncated) = withContext(Dispatchers.IO) {
                        val read = readLimited(context.contentResolver.openInputStream(uri), MAX_FILE_BYTES)
                        ReEngine.analyze(read.first) to read.second
                    }
                    analysis = loadedAnalysis
                    truncated = wasTruncated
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
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("HEX", "STRUCT", "STRINGS").forEach { candidate ->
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
                        "STRINGS" -> {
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
                        else -> {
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
}

@Composable
private fun labelMono() = MaterialTheme.typography.labelSmall.copy(
    fontFamily = FontFamily.Monospace,
    lineHeight = 16.sp,
)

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

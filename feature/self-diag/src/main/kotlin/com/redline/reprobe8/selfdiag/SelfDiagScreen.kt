package com.redline.reprobe8.selfdiag

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.plugin.theme.ReProbeColors
import com.redline.reprobe8.plugin.ui.ProbeSectionTitle
import com.redline.reprobe8.plugin.ui.ProbeStatusPill
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SelfDiagScreen(
    onSendToInference: (String) -> Unit,
    modifier: Modifier = Modifier,
    llmBaseUrl: String = DEFAULT_LLM_BASE_URL,
) {
    val context = LocalContext.current.applicationContext
    val collector = remember(context) { HostTelemetryCollector(context) }
    val scope = rememberCoroutineScope()
    var refreshToken by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    var saveStatus by remember { mutableStateOf<String?>(null) }
    var pendingSaveReport by rememberSaveable { mutableStateOf<String?>(null) }
    var serviceChecks by remember { mutableStateOf<List<String>>(emptyList()) }
    var checkingServices by remember { mutableStateOf(false) }

    val load by produceState<SelfDiagLoad>(
        initialValue = SelfDiagLoad(),
        collector,
        refreshToken,
    ) {
        value = try {
            SelfDiagLoad(telemetry = withContext(Dispatchers.IO) { collector.collect() })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            SelfDiagLoad(error = error.message ?: error::class.simpleName ?: "Telemetry collection failed")
        }
    }
    val telemetry = load.telemetry
    val report = remember(telemetry) { telemetry?.let(::buildSelfDiagReport) }
    val sensorLines by produceState<List<String>>(
        initialValue = emptyList(),
        context,
        refreshToken,
    ) {
        value = try {
            withContext(Dispatchers.Default) { DeviceSensorSnapshot(context).sample() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            listOf("Sensor snapshot unavailable: ${error.message ?: error::class.simpleName}")
        }
    }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val text = pendingSaveReport
        pendingSaveReport = null
        if (uri != null && text != null) {
            scope.launch {
                saveStatus = withContext(Dispatchers.IO) {
                    runCatching {
                        val stream = context.contentResolver.openOutputStream(uri)
                            ?: error("Unable to open output file")
                        stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        "REPORT SAVED"
                    }.getOrElse {
                        "SAVE FAILED // ${it.message ?: it::class.simpleName}"
                    }
                }
            }
        }
    }

    fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            // Settings activity unavailable.
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ReProbeColors.Charcoal)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "HOST READINESS // SELF-DIAGNOSIS",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "Readiness snapshot",
                    style = MaterialTheme.typography.titleMedium,
                    color = ReProbeColors.TextPrimary,
                )
            }
            TextButton(onClick = {
                copied = false
                saveStatus = null
                refreshToken += 1
            }) {
                Text(
                    text = "REFRESH",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        val snapshot = telemetry
        if (load.error != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Steel,
                border = BorderStroke(1.dp, ReProbeColors.Danger.copy(alpha = 0.6f)),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "SELF-DIAGNOSTICS UNAVAILABLE",
                        style = MaterialTheme.typography.labelMedium,
                        color = ReProbeColors.Danger,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = load.error ?: "Unknown telemetry error",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
            }
            return@Column
        }
        if (snapshot == null) {
            Text(
                text = "COLLECTING HOST TELEMETRY…",
                style = MaterialTheme.typography.labelMedium,
                color = ReProbeColors.Warning,
            )
            return@Column
        }
        if (snapshot.degradedSources.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Steel,
                border = BorderStroke(1.dp, ReProbeColors.Warning.copy(alpha = 0.6f)),
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "DEGRADED TELEMETRY",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                    Text(
                        text = "Unavailable sources: ${snapshot.degradedSources.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        val okChecks = snapshot.readiness.count { it.status == CheckStatus.OK }
        ProbeSectionTitle(
            "FEATURE READINESS",
            "${okChecks}/${snapshot.readiness.size} OK",
        )
        if (snapshot.readiness.isEmpty()) {
            Text(
                text = "Readiness checks unavailable.",
                style = MaterialTheme.typography.bodySmall,
                color = ReProbeColors.Warning,
            )
        } else {
            snapshot.readiness.forEach { check ->
                ReadinessRow(check)
                Spacer(Modifier.height(4.dp))
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TelemetryCard(
                title = "BATTERY",
                modifier = Modifier.weight(1f),
            ) {
                MetricLine(
                    label = "VOLTAGE",
                    value = snapshot.batteryVoltageMv?.let { "$it mV" } ?: "n/a",
                )
                MetricLine(
                    label = "CURRENT",
                    value = snapshot.batteryCurrentUa?.let { "$it µA" } ?: "n/a",
                )
                MetricLine(
                    label = "TEMP",
                    value = snapshot.batteryTempC?.let { String.format(Locale.US, "%.1f °C", it) } ?: "n/a",
                )
                MetricLine(
                    label = "STATE",
                    value = "${snapshot.chargingState} · ${snapshot.powerSource}",
                )
            }
            TelemetryCard(
                title = "MEMORY & STORAGE",
                modifier = Modifier.weight(1f),
            ) {
                val memoryDegraded = "memory" in snapshot.degradedSources
                val totalMb = snapshot.totalRamBytes / BYTES_PER_MB
                val availableMb = snapshot.availableRamBytes / BYTES_PER_MB
                MetricLine(label = "RAM AVAILABLE", value = if (memoryDegraded) "n/a" else "$availableMb MB")
                MetricLine(label = "RAM TOTAL", value = if (memoryDegraded) "n/a" else "$totalMb MB")
                MetricLine(
                    label = "LOW MEMORY",
                    value = if (memoryDegraded) "n/a" else if (snapshot.lowMemory) "YES · THRESHOLD ${snapshot.memoryThresholdBytes / BYTES_PER_MB} MB" else "NO",
                )
                MetricLine(
                    label = "STORAGE",
                    value = if (snapshot.storageTotalBytes > 0L) {
                        "${snapshot.storageFreeBytes / BYTES_PER_MB} / ${snapshot.storageTotalBytes / BYTES_PER_MB} MB"
                    } else {
                        "n/a"
                    },
                )
                MetricLine(
                    label = "APP HEAP",
                    value = if (snapshot.appHeapLimitBytes > 0L) {
                        "${snapshot.appHeapUsedBytes / BYTES_PER_MB} / ${snapshot.appHeapLimitBytes / BYTES_PER_MB} MB"
                    } else {
                        "n/a"
                    },
                )
                val fraction = if (!memoryDegraded && snapshot.totalRamBytes > 0L) {
                    (snapshot.availableRamBytes.toFloat() / snapshot.totalRamBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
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
                            .fillMaxWidth(fraction)
                            .height(4.dp)
                            .background(ReProbeColors.Crimson, RoundedCornerShape(2.dp)),
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TelemetryCard(
                title = "THERMAL",
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = snapshot.thermalStatus,
                    style = MaterialTheme.typography.labelLarge,
                    color = thermalColor(snapshot.thermalStatus),
                )
                Spacer(Modifier.height(4.dp))
                MetricLine(
                    label = "HEADROOM",
                    value = snapshot.thermalHeadroom?.let { String.format(Locale.US, "%.2f", it) } ?: "n/a",
                )
                Text(
                    text = "PowerManager.currentThermalStatus",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                    fontSize = 8.sp,
                )
            }
            val permissionsDegraded = "permissions" in snapshot.degradedSources
            val granted = snapshot.permissions.count { it.granted }
            TelemetryCard(
                title = "PERMISSIONS",
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = if (permissionsDegraded) {
                        "UNAVAILABLE"
                    } else {
                        "$granted / ${snapshot.permissions.size} GRANTED"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (!permissionsDegraded && granted == snapshot.permissions.size) {
                        ReProbeColors.Online
                    } else {
                        ReProbeColors.Warning
                    },
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Declared Android 17 permissions",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                    fontSize = 8.sp,
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        TelemetryCard(title = "DEVICE & BUILD") {
            MetricLine(label = "MODEL", value = snapshot.deviceModel)
            MetricLine(
                label = "ANDROID",
                value = "${snapshot.androidVersion} (API ${snapshot.sdkInt})",
            )
            MetricLine(label = "SECURITY PATCH", value = snapshot.securityPatch)
            MetricLine(label = "ABIS", value = snapshot.supportedAbis)
            MetricLine(label = "DISPLAY", value = snapshot.displaySummary)
            MetricLine(label = "UPTIME", value = formatUptime(snapshot.uptimeMs))
        }

        Spacer(Modifier.height(16.dp))
        ProbeSectionTitle("CONNECTIVITY", "LOCAL SNAPSHOT")
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            color = ReProbeColors.Steel,
            border = BorderStroke(1.dp, ReProbeColors.Border),
        ) {
            Text(
                text = snapshot.connectivityLines.joinToString("\n").ifBlank { "Connectivity snapshot unavailable." },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 15.sp,
                ),
                color = ReProbeColors.TextSecondary,
                modifier = Modifier.padding(10.dp),
            )
        }

        Spacer(Modifier.height(16.dp))
        ProbeSectionTitle("SENSORS", "LIVE SNAPSHOT")
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            color = ReProbeColors.Steel,
            border = BorderStroke(1.dp, ReProbeColors.Border),
        ) {
            Text(
                text = sensorLines.joinToString("\n").ifBlank { "Collecting sensor snapshot…" },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 15.sp,
                ),
                color = ReProbeColors.TextSecondary,
                modifier = Modifier.padding(10.dp),
            )
        }

        Spacer(Modifier.height(16.dp))
        ProbeSectionTitle("LOCAL SERVICE CHECKS", "LOOPBACK HEALTH")
        Text(
            text = "Checks the configured inference /health endpoint and PC tether loopback (:8090).",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !checkingServices,
            onClick = {
                checkingServices = true
                scope.launch {
                    serviceChecks = withContext(Dispatchers.IO) {
                        SelfDiagServiceChecks.check(llmBaseUrl)
                    }
                    checkingServices = false
                }
            },
        ) {
            Text(
                text = if (checkingServices) "CHECKING SERVICES…" else "RUN SERVICE CHECKS",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
            )
        }
        if (serviceChecks.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Steel,
                border = BorderStroke(1.dp, ReProbeColors.Border),
            ) {
                Text(
                    text = serviceChecks.joinToString("\n"),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 15.sp,
                    ),
                    color = ReProbeColors.TextSecondary,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        ProbeSectionTitle("PERMISSION AUDIT", "LIVE GRANT STATE")
        val permissionsDegraded = "permissions" in snapshot.degradedSources
        if (permissionsDegraded) {
            Text(
                text = "Permission audit unavailable; see degraded telemetry warning above.",
                style = MaterialTheme.typography.bodySmall,
                color = ReProbeColors.Warning,
            )
        } else {
            snapshot.permissions.forEach { audit ->
                PermissionRow(
                    audit = audit,
                    guidance = permissionGuidance(audit.permission),
                    onOpenSettings = ::openAppSettings,
                )
            }
        }

        report?.let { probeReport ->
            Spacer(Modifier.height(16.dp))
            ProbeSectionTitle("PROBE REPORT", probeReport.mode)
            val reportJson = probeReport.toCompactPromptJson()
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Steel,
                border = BorderStroke(1.dp, ReProbeColors.Border),
            ) {
                Text(
                    text = reportJson,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 15.sp,
                    ),
                    color = ReProbeColors.TextSecondary,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(10.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("RE Probe 8 Self-Diagnosis", reportJson),
                        )
                        copied = true
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 10.dp),
                ) {
                    Text(
                        text = if (copied) "COPIED" else "COPY REPORT",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                }
                Button(
                    onClick = {
                        pendingSaveReport = reportJson
                        saveLauncher.launch("reprobe8-selfdiag-${System.currentTimeMillis()}.json")
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 10.dp),
                ) {
                    Text(
                        text = "SAVE REPORT",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                    )
                }
            }
            saveStatus?.let { status ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (status.startsWith("REPORT SAVED")) ReProbeColors.Online else ReProbeColors.Danger,
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onSendToInference(reportJson) },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 12.dp),
            ) {
                Text(
                    text = "SEND SNAPSHOT TO INFERENCE",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Sends the compact ProbeReport JSON as a user message to the Inference cockpit.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
        }
    }
}

private const val BYTES_PER_MB = 1024L * 1024L

private data class SelfDiagLoad(
    val telemetry: HostTelemetry? = null,
    val error: String? = null,
)

private fun formatUptime(ms: Long): String {
    if (ms <= 0L) return "n/a"
    val totalSeconds = ms / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return "${hours}h ${minutes}m ${seconds}s"
}

@Composable
private fun ReadinessRow(check: ReadinessCheck) {
    val accent = when (check.status) {
        CheckStatus.OK -> ReProbeColors.Online
        CheckStatus.WARN -> ReProbeColors.Warning
        CheckStatus.FAIL -> ReProbeColors.Danger
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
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
                    text = check.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = ReProbeColors.TextPrimary,
                )
                Text(
                    text = check.detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            ProbeStatusPill(check.status.name, accent)
        }
    }
}

@Composable
private fun TelemetryCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = ReProbeColors.Steel,
        border = BorderStroke(1.dp, ReProbeColors.Border),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Crimson,
            )
            Spacer(Modifier.height(6.dp))
            content()
        }
    }
}

@Composable
private fun MetricLine(label: String, value: String) {
    Column(modifier = Modifier.padding(bottom = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
            fontSize = 8.sp,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = ReProbeColors.TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PermissionRow(
    audit: PermissionAudit,
    guidance: PermissionGuidance,
    onOpenSettings: () -> Unit,
) {
    val granted = audit.granted
    val accent = if (granted) ReProbeColors.Online else ReProbeColors.Danger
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
                    text = shortPermissionLabel(audit.permission),
                    style = MaterialTheme.typography.labelMedium,
                    color = ReProbeColors.TextPrimary,
                )
                Text(
                    text = audit.permission,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                    fontSize = 8.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = guidance.purpose,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                    fontSize = 8.sp,
                )
                Text(
                    text = if (guidance.runtime) "RUNTIME" else "NORMAL",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                    fontSize = 8.sp,
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                ProbeStatusPill(if (granted) "GRANTED" else "DENIED", accent)
                if (!granted) {
                    TextButton(onClick = onOpenSettings) {
                        Text(
                            text = "SETTINGS",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                    }
                }
            }
        }
    }
}

private fun thermalColor(status: String): Color = when (status) {
    "NONE", "LIGHT" -> ReProbeColors.Online
    "MODERATE", "SEVERE" -> ReProbeColors.Warning
    "CRITICAL", "EMERGENCY", "SHUTDOWN" -> ReProbeColors.Danger
    else -> ReProbeColors.TextPrimary
}

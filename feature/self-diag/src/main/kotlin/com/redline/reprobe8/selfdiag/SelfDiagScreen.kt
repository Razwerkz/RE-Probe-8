package com.redline.reprobe8.selfdiag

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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redline.reprobe8.plugin.theme.ReProbeColors
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SelfDiagScreen(
    onSendToInference: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current.applicationContext
    val collector = remember(context) { HostTelemetryCollector(context) }
    var refreshToken by remember { mutableIntStateOf(0) }
    val load by produceState<SelfDiagLoad>(
        initialValue = SelfDiagLoad(),
        collector,
        refreshToken,
    ) {
        value = try {
            SelfDiagLoad(telemetry = withContext(Dispatchers.IO) { collector.collect() })
        } catch (error: Throwable) {
            SelfDiagLoad(error = error.message ?: error::class.simpleName ?: "Telemetry collection failed")
        }
    }
    val telemetry = load.telemetry
    val report = remember(telemetry) { telemetry?.let(::buildSelfDiagReport) }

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
            TextButton(onClick = { refreshToken += 1 }) {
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
                title = "MEMORY",
                modifier = Modifier.weight(1f),
            ) {
                val memoryDegraded = "memory" in snapshot.degradedSources
                val totalMb = snapshot.totalRamBytes / BYTES_PER_MB
                val availableMb = snapshot.availableRamBytes / BYTES_PER_MB
                MetricLine(label = "AVAILABLE", value = if (memoryDegraded) "n/a" else "$availableMb MB")
                MetricLine(label = "TOTAL", value = if (memoryDegraded) "n/a" else "$totalMb MB")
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
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "ActivityManager.MemoryInfo",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                    fontSize = 8.sp,
                )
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

        Spacer(Modifier.height(16.dp))
        Text(
            text = "PERMISSION AUDIT // LIVE GRANT STATE",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
        Spacer(Modifier.height(6.dp))
        val permissionsDegraded = "permissions" in snapshot.degradedSources
        if (permissionsDegraded) {
            Text(
                text = "Permission audit unavailable; see degraded telemetry warning above.",
                style = MaterialTheme.typography.bodySmall,
                color = ReProbeColors.Warning,
            )
        } else {
            snapshot.permissions.forEach { audit ->
                PermissionRow(audit = audit)
            }
        }

        report?.let { probeReport ->
            Spacer(Modifier.height(16.dp))
            Text(
                text = "PROBE REPORT // ${probeReport.mode}",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
            Spacer(Modifier.height(6.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Steel,
                border = BorderStroke(1.dp, ReProbeColors.Border),
            ) {
                Text(
                    text = probeReport.toCompactPromptJson(),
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
            Button(
                onClick = { onSendToInference(probeReport.toCompactPromptJson()) },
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PermissionRow(audit: PermissionAudit) {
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
            }
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = accent.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.7f)),
            ) {
                Text(
                    text = if (granted) "GRANTED" else "DENIED",
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                )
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

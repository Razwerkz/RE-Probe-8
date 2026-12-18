package com.redline.reprobe8.bluetooth

import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.redline.reprobe8.plugin.CaptureRelay
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.theme.ReProbeColors
import com.redline.reprobe8.plugin.ui.ProbeLinesDialog
import com.redline.reprobe8.plugin.ui.ProbeStatusPill
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val BLE_PERMISSIONS = listOf(
    DeclaredPermissions.BLUETOOTH_SCAN,
    DeclaredPermissions.BLUETOOTH_CONNECT,
    DeclaredPermissions.ACCESS_FINE_LOCATION,
)

@Composable
fun BluetoothScreen(
    modifier: Modifier = Modifier,
    onSendToInference: (String) -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val engine = remember(context) { BleProbeEngine(context) }
    val scope = rememberCoroutineScope()

    fun hasAllPermissions(): Boolean = BLE_PERMISSIONS.all { permission ->
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    var permissionGranted by remember { mutableStateOf(hasAllPermissions()) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grantResult ->
        val granted = BLE_PERMISSIONS.all { permission ->
            grantResult[permission] == true ||
                ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }
        permissionGranted = granted
        val action = pendingAction
        pendingAction = null
        if (granted) action?.invoke()
    }

    fun withPermissions(action: () -> Unit) {
        val granted = hasAllPermissions()
        permissionGranted = granted
        if (granted) {
            action()
        } else {
            pendingAction = action
            launcher.launch(BLE_PERMISSIONS.toTypedArray())
        }
    }

    var nowMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var isScanning by remember { mutableStateOf(false) }
    var isExploring by remember { mutableStateOf(false) }
    var isReadingValues by remember { mutableStateOf(false) }
    var scanOutcome by remember { mutableStateOf<BleScanOutcome?>(null) }
    var gattOutcome by remember { mutableStateOf<BleGattOutcome?>(null) }
    var notifyDevice by remember { mutableStateOf<BleScanDevice?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            nowMs = SystemClock.elapsedRealtime()
            delay(500L)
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
                    text = "BLUETOOTH / BLE PROBES",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "BLE scanner + GATT explorer",
                    style = MaterialTheme.typography.titleMedium,
                    color = ReProbeColors.TextPrimary,
                )
            }
            ProbeStatusPill(
                text = if (permissionGranted) "PERMISSIONS GRANTED" else "PERMISSIONS NEEDED",
                color = if (permissionGranted) ReProbeColors.Online else ReProbeColors.Warning,
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProbeStatusPill("4 SCANS / 30s THROTTLE", ReProbeColors.Crimson)
            ProbeStatusPill("OPT-IN GATT READS / NOTIFY", ReProbeColors.Online)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Scanning is manual and bounded to 5 seconds. GATT exploration lists structure only. READ VALUES reads PROPERTY_READ characteristics sequentially only when requested. NOTIFY VIEWER writes CCCD 0x2902 only when you explicitly subscribe, streams timestamped decoded updates, and unsubscribes on close.",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextSecondary,
        )

        if (!permissionGranted) {
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                pendingAction = null
                launcher.launch(BLE_PERMISSIONS.toTypedArray())
            }) {
                Text(
                    text = "GRANT BLUETOOTH PERMISSIONS",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Button(
                enabled = !isScanning && !isExploring && !isReadingValues,
                onClick = {
                    withPermissions {
                        if (!isScanning && !isExploring && !isReadingValues) {
                            isScanning = true
                            scanOutcome = null
                            scope.launch {
                                val outcome = try {
                                    engine.scanBle(5_000L)
                                } catch (error: Exception) {
                                    BleScanOutcome.Failure(
                                        error.message ?: error::class.simpleName ?: "BLE scan failed.",
                                    )
                                }
                                scanOutcome = outcome
                                isScanning = false
                                nowMs = SystemClock.elapsedRealtime()
                            }
                        }
                    }
                },
            ) {
                Text(
                    text = if (isScanning) "SCANNING…" else "SCAN BLE (5s)",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }
            Spacer(Modifier.width(10.dp))
            val remaining = BleScanGuard.remainingStarts(nowMs)
            Text(
                text = "STARTS LEFT IN WINDOW: $remaining",
                style = MaterialTheme.typography.labelSmall,
                color = if (remaining == 0) ReProbeColors.Warning else ReProbeColors.TextSecondary,
            )
        }

        if (isExploring || isReadingValues) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (isReadingValues) {
                    "READING GATT VALUES…"
                } else {
                    "GATT DISCOVERY IN PROGRESS…"
                },
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Warning,
            )
        }

        Spacer(Modifier.height(14.dp))
        when (val outcome = scanOutcome) {
            null -> if (isScanning) {
                Text(
                    text = "SCANNING BLE FOR 5s…",
                    style = MaterialTheme.typography.labelMedium,
                    color = ReProbeColors.Warning,
                )
            }

            is BleScanOutcome.Failure -> Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Steel,
                border = BorderStroke(1.dp, ReProbeColors.Danger.copy(alpha = 0.6f)),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "BLE SCAN FAILED",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Danger,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = outcome.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
            }

            is BleScanOutcome.Throttled -> {
                val waitSeconds = (outcome.retryAfterMs + 999L) / 1000L
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    color = ReProbeColors.Steel,
                    border = BorderStroke(1.dp, ReProbeColors.Warning.copy(alpha = 0.6f)),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "THROTTLE GUARD // 4 scans per 30s",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Wait ${waitSeconds}s before the next BLE scan.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ReProbeColors.TextSecondary,
                        )
                    }
                }
            }

            is BleScanOutcome.Success -> {
                val result = outcome.result
                Text(
                    text = "FOUND ${result.devices.size} DEVICE${if (result.devices.size == 1) "" else "S"} IN ${result.elapsedMs} ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(6.dp))
                if (result.devices.isEmpty()) {
                    Text(
                        text = "No BLE advertisers observed within the 5s window.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                } else {
                    result.devices.forEach { device ->
                        BleDeviceCard(
                            device = device,
                            enabled = !isScanning && !isExploring && !isReadingValues,
                            onExploreGatt = {
                                withPermissions {
                                    if (!isExploring && !isReadingValues) {
                                        isExploring = true
                                        gattOutcome = null
                                        scope.launch {
                                            gattOutcome = engine.exploreGatt(device.address)
                                            isExploring = false
                                        }
                                    }
                                }
                            },
                            onReadValues = {
                                withPermissions {
                                    if (!isExploring && !isReadingValues) {
                                        isReadingValues = true
                                        gattOutcome = null
                                        scope.launch {
                                            gattOutcome = engine.readGattValues(device.address)
                                            isReadingValues = false
                                        }
                                    }
                                }
                            },
                            onOpenNotify = {
                                withPermissions {
                                    if (!isExploring && !isReadingValues) {
                                        notifyDevice = device
                                    }
                                }
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = "Permissions used: BLUETOOTH_SCAN, BLUETOOTH_CONNECT, ACCESS_FINE_LOCATION. Scan results are not stored or uploaded.",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }

    gattOutcome?.let { outcome ->
        val title = when (outcome) {
            is BleGattOutcome.Success -> outcome.title
            is BleGattOutcome.Failure -> "GATT EXPLORER FAILED"
        }
        val lines = when (outcome) {
            is BleGattOutcome.Success -> outcome.lines
            is BleGattOutcome.Failure -> listOf(outcome.message)
        }
        val report = buildString {
            appendLine(title)
            lines.forEach { appendLine(it) }
        }.trimEnd()
        ProbeLinesDialog(
            title = title,
            lines = lines,
            onDismiss = { gattOutcome = null },
            onSendToInference = {
                onSendToInference(report)
                gattOutcome = null
            },
            onSaveToLocker = {
                CaptureRelay.saveText(
                    mode = "BLUETOOTH",
                    title = title,
                    text = report,
                    mimeType = "text/plain",
                    tags = listOf("bluetooth", "gatt"),
                )
            },
        )
    }

    notifyDevice?.let { device ->
        BleNotifyDialog(
            device = device,
            engine = engine,
            onDismiss = { notifyDevice = null },
            onSendToInference = { report ->
                onSendToInference(report)
                notifyDevice = null
            },
        )
    }
}

@Composable
private fun BleDeviceCard(
    device: BleScanDevice,
    enabled: Boolean,
    onExploreGatt: () -> Unit,
    onReadValues: () -> Unit,
    onOpenNotify: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = ReProbeColors.Steel,
        border = BorderStroke(1.dp, ReProbeColors.Border),
    ) {
        Column(modifier = Modifier.padding(11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.name?.takeIf { it.isNotBlank() } ?: "(unnamed BLE device)",
                        style = MaterialTheme.typography.titleMedium,
                        color = ReProbeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = device.address,
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                Spacer(Modifier.width(8.dp))
                ProbeStatusPill("RSSI ${device.rssi} dBm", ReProbeColors.TextSecondary)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Advertised service UUIDs: ${device.serviceUuids.size}",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val advertisementDetail = buildList {
                device.connectable?.let { add(if (it) "CONNECTABLE" else "NON-CONNECTABLE") }
                device.txPower?.let { add("TX $it dBm") }
                device.manufacturerData.forEach { (company, data) ->
                    add("MFR 0x${company.toString(16).uppercase()} $data")
                }
                device.serviceData.forEach { (uuid, data) ->
                    add("SVC $uuid=$data")
                }
            }.joinToString(" · ")
            if (advertisementDetail.isNotBlank()) {
                Text(
                    text = advertisementDetail,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(onClick = onExploreGatt, enabled = enabled) {
                    Text(
                        text = "EXPLORE GATT",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Crimson,
                    )
                }
                TextButton(onClick = onReadValues, enabled = enabled) {
                    Text(
                        text = "READ VALUES",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                }
                TextButton(onClick = onOpenNotify, enabled = enabled) {
                    Text(
                        text = "NOTIFY VIEWER",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                }
            }
        }
    }
}

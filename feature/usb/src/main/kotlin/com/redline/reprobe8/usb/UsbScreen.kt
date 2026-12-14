package com.redline.reprobe8.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.core.content.ContextCompat
import com.redline.reprobe8.plugin.theme.ReProbeColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun UsbScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val collector = remember(context) { UsbHostCollector(context) }
    var refreshToken by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf<UsbHostSnapshot?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var isScanning by remember { mutableStateOf(true) }

    LaunchedEffect(collector, refreshToken) {
        isScanning = true
        scanError = null
        runCatching { withContext(Dispatchers.IO) { collector.collect() } }
            .onSuccess { snapshot = it }
            .onFailure { scanError = it.message ?: it::class.simpleName ?: "USB descriptor scan failed" }
        isScanning = false
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                refreshToken += 1
            }
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // Receiver was already unregistered by the system.
            }
        }
    }

    val current = snapshot
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ReProbeColors.Charcoal)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "USB HOST DESCRIPTOR ENGINE",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "OTG descriptor monitor",
                    style = MaterialTheme.typography.titleMedium,
                    color = ReProbeColors.TextPrimary,
                )
            }
            TextButton(
                onClick = { refreshToken += 1 },
                enabled = !isScanning,
            ) {
                Text(
                    text = if (isScanning) "SCANNING" else "REFRESH",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(
                text = if (current?.hostSupported == true) "USB HOST SUPPORTED" else "USB HOST UNAVAILABLE",
                color = if (current?.hostSupported == true) ReProbeColors.Online else ReProbeColors.Warning,
            )
            StatusPill(
                text = "PASSIVE ONLY / READ-ONLY",
                color = ReProbeColors.Crimson,
            )
            Spacer(Modifier.weight(1f))
            current?.let {
                Text(
                    text = "${it.devices.size} DEVICE${if (it.devices.size == 1) "" else "S"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        when {
            scanError != null -> Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = ReProbeColors.Steel,
                border = BorderStroke(1.dp, ReProbeColors.Danger.copy(alpha = 0.6f)),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "USB SCAN FAILED",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Danger,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = scanError ?: "Unknown error",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
            }

            current == null -> Text(
                text = "SCANNING USB BUS…",
                style = MaterialTheme.typography.labelMedium,
                color = ReProbeColors.Warning,
            )

            current.devices.isEmpty() -> EmptyUsbState(hostSupported = current.hostSupported)

            else -> current.devices.forEach { device ->
                UsbDeviceCard(device = device)
                Spacer(Modifier.height(10.dp))
            }
        }

        if (current != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Descriptor data is read-only. Milestone 2 does not request device access, claim interfaces, or perform transfers.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun StatusPill(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.55f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontSize = 9.sp,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun EmptyUsbState(hostSupported: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = ReProbeColors.Steel,
        border = BorderStroke(1.dp, ReProbeColors.Border),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = if (hostSupported) "NO USB DEVICE ATTACHED" else "USB HOST NOT REPORTED",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Warning,
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = if (hostSupported) {
                    "No USB device attached. Connect an OTG device or adapter. Attachment is detected automatically; no interface is opened."
                } else {
                    "This device does not report the USB host feature. Connect a USB-C OTG adapter or check the host hardware."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = ReProbeColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun UsbDeviceCard(device: UsbDeviceDescriptor) {
    var expanded by rememberSaveable(device.deviceId) { mutableStateOf(true) }
    val endpointCount = device.configurations.sumOf { configuration ->
        configuration.interfaces.sumOf { it.endpoints.size }
    }
    val interfaceCount = device.configurations.sumOf { it.interfaces.size }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = ReProbeColors.Steel,
        border = BorderStroke(1.dp, ReProbeColors.Border),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = ReProbeColors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = UsbIds.formatVidPid(device.vendorId, device.productId),
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                Spacer(Modifier.width(8.dp))
                StatusPill(
                    text = if (device.permissionsGranted) "ACCESS GRANTED" else "ACCESS DENIED",
                    color = if (device.permissionsGranted) ReProbeColors.Online else ReProbeColors.Warning,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "CLASS ${device.deviceClassName} · ${device.configurations.size} CONFIG · $interfaceCount IF · $endpointCount EP",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { expanded = !expanded }) {
                Text(
                    text = if (expanded) "HIDE DESCRIPTOR TREE" else "SHOW DESCRIPTOR TREE",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
            }
            if (expanded) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(6.dp),
                    color = ReProbeColors.Charcoal,
                    border = BorderStroke(1.dp, ReProbeColors.Border),
                ) {
                    Text(
                        text = formatUsbDeviceTree(device),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 15.sp,
                        ),
                        color = ReProbeColors.TextSecondary,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }
    }
}

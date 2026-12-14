package com.redline.reprobe8.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.core.content.ContextCompat
import com.redline.reprobe8.plugin.theme.ReProbeColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ACTION_USB_PERMISSION = "com.redline.reprobe8.USB_PERMISSION"

@Composable
fun UsbScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val collector = remember(context) { UsbHostCollector(context) }
    val engine = remember(context) { UsbProbeEngine(context) }
    val usbManager = remember(context) {
        context.getSystemService(Context.USB_SERVICE) as? UsbManager
    }
    val scope = rememberCoroutineScope()
    var refreshToken by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf<UsbHostSnapshot?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var isScanning by remember { mutableStateOf(true) }
    var isProbing by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<UsbProbeEngine.ProbeResult?>(null) }
    var rawDialogDevice by remember { mutableStateOf<UsbDeviceDescriptor?>(null) }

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
            addAction(ACTION_USB_PERMISSION)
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

    fun findUsbDevice(deviceId: Int): UsbDevice? =
        usbManager?.deviceList?.values?.firstOrNull { it.deviceId == deviceId }

    fun requestPermission(deviceId: Int) {
        val device = findUsbDevice(deviceId) ?: return
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            deviceId,
            intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        usbManager?.requestPermission(device, pendingIntent)
    }

    fun runProbe(deviceId: Int, probe: suspend (UsbDevice) -> UsbProbeEngine.ProbeResult) {
        if (isProbing) return
        val device = findUsbDevice(deviceId)
        if (device == null) {
            probeResult = UsbProbeEngine.ProbeResult.Failure("USB device is no longer attached.")
            return
        }
        isProbing = true
        scope.launch {
            probeResult = probe(device)
            isProbing = false
            refreshToken += 1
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
                text = "MANUAL / READ-ONLY PROBES",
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
                UsbDeviceCard(
                    device = device,
                    isProbing = isProbing,
                    onRequestPermission = { requestPermission(device.deviceId) },
                    onCdcMonitor = {
                        runProbe(device.deviceId) { engine.monitorCdc(it) }
                    },
                    onHidMonitor = {
                        runProbe(device.deviceId) { engine.monitorHid(it) }
                    },
                    onInquireMassStorage = {
                        runProbe(device.deviceId) { engine.inquireMassStorage(it) }
                    },
                    onRawEndpoint = { rawDialogDevice = device },
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        if (current != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Class probes are manual and permission-gated. CDC/HID are input-only; Mass Storage sends INQUIRY + READ CAPACITY only. No media blocks are read or written.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
        }
    }

    probeResult?.let { result ->
        ProbeResultDialog(result = result, onDismiss = { probeResult = null })
    }

    rawDialogDevice?.let { device ->
        RawEndpointDialog(
            device = device,
            onDismiss = { rawDialogDevice = null },
            onExecute = { endpoint, payload ->
                rawDialogDevice = null
                runProbe(device.deviceId) {
                    engine.rawTransfer(
                        device = it,
                        endpointAddress = endpoint.address,
                        directionIn = endpoint.direction.equals("IN", ignoreCase = true),
                        payload = payload,
                    )
                }
            },
        )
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
                    "No USB device attached. Connect an OTG device or adapter. Attachment is detected automatically; no interface is opened without your action."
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
private fun UsbDeviceCard(
    device: UsbDeviceDescriptor,
    isProbing: Boolean,
    onRequestPermission: () -> Unit,
    onCdcMonitor: () -> Unit,
    onHidMonitor: () -> Unit,
    onInquireMassStorage: () -> Unit,
    onRawEndpoint: () -> Unit,
) {
    var expanded by rememberSaveable(device.deviceId) { mutableStateOf(true) }
    val endpointCount = device.configurations.sumOf { configuration ->
        configuration.interfaces.sumOf { it.endpoints.size }
    }
    val interfaceCount = device.configurations.sumOf { it.interfaces.size }
    val hasCdc = UsbClassRouter.findCdcDataInterface(device) != null
    val hasHid = UsbClassRouter.findHidInterface(device) != null
    val hasMassStorage = UsbClassRouter.findMassStorageInterface(device) != null
    val hasRawEndpoint = rawEndpointOptions(device).isNotEmpty()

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
            if (!device.permissionsGranted) {
                Text(
                    text = "Android USB access is required before a class probe can open this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(5.dp))
                Button(onClick = onRequestPermission) {
                    Text(
                        text = "REQUEST USB ACCESS",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
            } else if (hasCdc || hasHid || hasMassStorage) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (hasCdc) {
                        TextButton(onClick = onCdcMonitor, enabled = !isProbing) {
                            Text(
                                text = "CDC MONITOR",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Crimson,
                            )
                        }
                    }
                    if (hasHid) {
                        TextButton(onClick = onHidMonitor, enabled = !isProbing) {
                            Text(
                                text = "HID MONITOR",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Crimson,
                            )
                        }
                    }
                    if (hasMassStorage) {
                        TextButton(onClick = onInquireMassStorage, enabled = !isProbing) {
                            Text(
                                text = "MSC INQUIRY",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Crimson,
                            )
                        }
                    }
                }
                if (hasRawEndpoint) {
                    TextButton(onClick = onRawEndpoint, enabled = !isProbing) {
                        Text(
                            text = "RAW ENDPOINT WORKBENCH",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }
                }
                if (isProbing) {
                    Text(
                        text = "PROBE IN PROGRESS…",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                }
            } else {
                if (hasRawEndpoint) {
                    TextButton(onClick = onRawEndpoint, enabled = !isProbing) {
                        Text(
                            text = "RAW ENDPOINT WORKBENCH",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }
                } else {
                    Text(
                        text = "No CDC, HID, Mass Storage, or raw bulk/interrupt endpoint is exposed by this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
            }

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

@Composable
private fun ProbeResultDialog(
    result: UsbProbeEngine.ProbeResult,
    onDismiss: () -> Unit,
) {
    val title = when (result) {
        is UsbProbeEngine.ProbeResult.Success -> result.title
        is UsbProbeEngine.ProbeResult.Failure -> "USB PROBE FAILED"
    }
    val lines = when (result) {
        is UsbProbeEngine.ProbeResult.Success -> result.lines
        is UsbProbeEngine.ProbeResult.Failure -> listOf(result.message)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                lines.forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 16.sp,
                        ),
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(3.dp))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("CLOSE", style = MaterialTheme.typography.labelSmall)
            }
        },
    )
}


private data class RawEndpointOption(
    val interfaceId: Int,
    val endpoint: UsbEndpointDescriptor,
)

private fun rawEndpointOptions(device: UsbDeviceDescriptor): List<RawEndpointOption> =
    device.configurations.flatMap { configuration ->
        configuration.interfaces.flatMap { usbInterface ->
            usbInterface.endpoints
                .filter(RawTransfer::isSupportedEndpoint)
                .map { endpoint -> RawEndpointOption(usbInterface.id, endpoint) }
        }
    }

@Composable
private fun RawEndpointDialog(
    device: UsbDeviceDescriptor,
    onDismiss: () -> Unit,
    onExecute: (UsbEndpointDescriptor, ByteArray) -> Unit,
) {
    val options = remember(device) { rawEndpointOptions(device) }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var payloadText by rememberSaveable { mutableStateOf("") }
    var receiveLengthText by rememberSaveable { mutableStateOf("64") }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val selected = options.firstOrNull { option ->
        "${option.interfaceId}:${option.endpoint.address}" == selectedKey
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "RAW ENDPOINT WORKBENCH",
                style = MaterialTheme.typography.labelLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "Manual, one-shot USB transfer. Bulk/interrupt only. A failed or timed-out transfer is aborted; no retries are automatic.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(8.dp))
                options.forEach { option ->
                    val key = "${option.interfaceId}:${option.endpoint.address}"
                    val isSelected = key == selectedKey
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                            .clickable { selectedKey = key },
                        shape = RoundedCornerShape(6.dp),
                        color = if (isSelected) ReProbeColors.CrimsonDim.copy(alpha = 0.45f) else ReProbeColors.Charcoal,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) ReProbeColors.Crimson else ReProbeColors.Border,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(9.dp)) {
                            Text(
                                text = "IF ${option.interfaceId} · EP 0x" +
                                    option.endpoint.address.toString(16).uppercase().padStart(2, '0') +
                                    " ${option.endpoint.direction} ${option.endpoint.type}",
                                style = MaterialTheme.typography.labelMedium,
                                color = ReProbeColors.TextPrimary,
                            )
                            Text(
                                text = "max packet ${option.endpoint.maxPacketSize} · interval ${option.endpoint.interval}",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.TextSecondary,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (selected != null) {
                    if (selected.endpoint.direction.equals("IN", ignoreCase = true)) {
                        OutlinedTextField(
                            value = receiveLengthText,
                            onValueChange = {
                                receiveLengthText = it.filter(Char::isDigit)
                                error = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = {
                                Text("RECEIVE LENGTH (BYTES)", style = MaterialTheme.typography.labelSmall)
                            },
                        )
                    } else {
                        OutlinedTextField(
                            value = payloadText,
                            onValueChange = {
                                payloadText = it
                                error = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = {
                                Text("HEX PAYLOAD (OUT)", style = MaterialTheme.typography.labelSmall)
                            },
                        )
                    }
                } else {
                    Text(
                        text = "Select an endpoint above.",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = confirmed,
                        onCheckedChange = { confirmed = it },
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "I understand this is a manual USB transfer.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                if (error != null) {
                    Text(
                        text = "ERROR // $error",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Danger,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = confirmed && selected != null,
                onClick = {
                    val endpoint = selected ?: return@TextButton
                    if (endpoint.endpoint.direction.equals("IN", ignoreCase = true)) {
                        val length = receiveLengthText.toIntOrNull()
                        if (length == null || length !in 1..65_536) {
                            error = "Receive length must be 1..65536 bytes."
                        } else {
                            onExecute(endpoint.endpoint, ByteArray(length))
                        }
                    } else {
                        val parsed = RawTransfer.parseHexPayload(payloadText)
                        parsed.fold(
                            onSuccess = { bytes ->
                                if (bytes.isEmpty()) {
                                    error = "OUT payload is empty."
                                } else {
                                    onExecute(endpoint.endpoint, bytes)
                                }
                            },
                            onFailure = { error = it.message ?: "Invalid hex payload." },
                        )
                    }
                },
            ) {
                Text("EXECUTE", style = MaterialTheme.typography.labelSmall)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", style = MaterialTheme.typography.labelSmall)
            }
        },
    )
}

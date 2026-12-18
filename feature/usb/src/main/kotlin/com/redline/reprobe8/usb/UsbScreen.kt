package com.redline.reprobe8.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import com.redline.reprobe8.plugin.CaptureRelay
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.ReInputRelay
import com.redline.reprobe8.plugin.theme.ReProbeColors
import com.redline.reprobe8.plugin.ui.ProbeChoiceChip
import com.redline.reprobe8.plugin.ui.ProbeLinesDialog
import com.redline.reprobe8.plugin.ui.ProbeStatusPill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ACTION_USB_PERMISSION = "com.redline.reprobe8.USB_PERMISSION"

private data class RawDescriptorDialogState(
    val deviceName: String,
    val vidPid: String,
    val bytes: ByteArray,
    val lines: List<String>,
)

@Composable
fun UsbScreen(
    modifier: Modifier = Modifier,
    onSendToInference: (String) -> Unit = {},
) {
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
    var rawDescriptorState by remember { mutableStateOf<RawDescriptorDialogState?>(null) }
    var serialDialogDevice by remember { mutableStateOf<UsbDeviceDescriptor?>(null) }
    var pendingHidAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val hidPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            pendingHidAction?.invoke()
        } else {
            probeResult = UsbProbeEngine.ProbeResult.Failure(
                "Android 17 requires the ACCESS_HID permission before accessing HID devices.",
            )
        }
        pendingHidAction = null
    }

    LaunchedEffect(collector, refreshToken) {
        isScanning = true
        scanError = null
        try {
            snapshot = withContext(Dispatchers.IO) { collector.collect() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            scanError = error.message ?: error::class.simpleName ?: "USB descriptor scan failed"
        }
        isScanning = false
    }

    DisposableEffect(context) {
        val deviceReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                refreshToken += 1
            }
        }
        val permissionReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                refreshToken += 1
            }
        }
        val deviceFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        val permissionFilter = IntentFilter(ACTION_USB_PERMISSION)
        ContextCompat.registerReceiver(context, deviceReceiver, deviceFilter, ContextCompat.RECEIVER_EXPORTED)
        ContextCompat.registerReceiver(
            context,
            permissionReceiver,
            permissionFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose {
            try {
                context.unregisterReceiver(deviceReceiver)
            } catch (_: IllegalArgumentException) {
                // Receiver was already unregistered by the system.
            }
            try {
                context.unregisterReceiver(permissionReceiver)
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

    fun dumpRawDescriptors(descriptor: UsbDeviceDescriptor) {
        if (isProbing) return
        val device = findUsbDevice(descriptor.deviceId)
        if (device == null) {
            probeResult = UsbProbeEngine.ProbeResult.Failure("USB device is no longer attached.")
            return
        }
        isProbing = true
        scope.launch {
            when (val result = engine.readRawDescriptors(device)) {
                is RawDescriptorResult.Success -> {
                    rawDescriptorState = RawDescriptorDialogState(
                        deviceName = descriptor.displayName,
                        vidPid = UsbIds.formatVidPid(descriptor.vendorId, descriptor.productId),
                        bytes = result.bytes,
                        lines = result.lines,
                    )
                }

                is RawDescriptorResult.Failure -> {
                    probeResult = UsbProbeEngine.ProbeResult.Failure(result.message)
                }
            }
            isProbing = false
            refreshToken += 1
        }
    }

    fun runHidProbe(deviceId: Int) {
        val action = { runProbe(deviceId) { engine.monitorHid(it) } }
        val granted = ContextCompat.checkSelfPermission(context, DeclaredPermissions.ACCESS_HID) ==
            PackageManager.PERMISSION_GRANTED
        if (!hidPermissionRequired(Build.VERSION.SDK_INT, granted)) {
            action()
        } else {
            pendingHidAction = action
            hidPermissionLauncher.launch(DeclaredPermissions.ACCESS_HID)
        }
    }

    val current = snapshot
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
            ProbeStatusPill(
                text = if (current?.hostSupported == true) "USB HOST SUPPORTED" else "USB HOST UNAVAILABLE",
                color = if (current?.hostSupported == true) ReProbeColors.Online else ReProbeColors.Warning,
            )
            ProbeStatusPill(
                text = "MANUAL PROBES · EXPLICIT TRANSFERS",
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
                    onLiveSerial = { serialDialogDevice = device },
                    onHidMonitor = {
                        runHidProbe(device.deviceId)
                    },
                    onInquireMassStorage = {
                        runProbe(device.deviceId) { engine.inquireMassStorage(it) }
                    },
                    onRawEndpoint = { rawDialogDevice = device },
                    onDumpRawDescriptors = { dumpRawDescriptors(device) },
                    onSendDescriptors = { onSendToInference(formatUsbDeviceTree(device)) },
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        if (current != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Class probes are manual and permission-gated. The live serial terminal initializes CDC-ACM or supported UART bridges and streams RX until stopped; TX stays disabled until ARM TX is checked. HID reads one input report; Mass Storage sends INQUIRY + READ CAPACITY only. No media blocks are read or written. Raw endpoint and EP0 CONTROL IN transfers are separate and explicitly confirmed.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
        }
    }

    probeResult?.let { result ->
        val title = when (result) {
            is UsbProbeEngine.ProbeResult.Success -> result.title
            is UsbProbeEngine.ProbeResult.Failure -> "USB PROBE FAILED"
        }
        val lines = when (result) {
            is UsbProbeEngine.ProbeResult.Success -> result.lines
            is UsbProbeEngine.ProbeResult.Failure -> listOf(result.message)
        }
        val report = buildString {
            appendLine(title)
            lines.forEach { appendLine(it) }
        }.trimEnd()
        ProbeLinesDialog(
            title = title,
            lines = lines,
            onDismiss = { probeResult = null },
            onSendToInference = {
                onSendToInference(report)
                probeResult = null
            },
        )
    }

    rawDescriptorState?.let { state ->
        RawDescriptorsDialog(
            state = state,
            onDismiss = { rawDescriptorState = null },
            onSaveToLocker = {
                CaptureRelay.saveBinary(
                    mode = "USB",
                    title = "Raw descriptors · ${state.deviceName}",
                    bytes = state.bytes,
                    fileName = "usb-raw-descriptors.bin",
                    tags = listOf("usb", "descriptors", state.vidPid),
                ) != null
            },
            onOpenInRe = {
                ReInputRelay.submit(
                    name = "${state.deviceName} raw descriptors",
                    bytes = state.bytes,
                    sourceLabel = "USB",
                )
                rawDescriptorState = null
            },
            onSendToInference = {
                val report = buildString {
                    appendLine("RAW USB DESCRIPTORS · ${state.deviceName} · ${state.vidPid}")
                    state.lines.forEach { appendLine(it) }
                }.trimEnd()
                onSendToInference(report)
                rawDescriptorState = null
            },
        )
    }

    serialDialogDevice?.let { device ->
        LiveSerialTerminalDialog(
            device = device,
            engine = engine,
            findDevice = { findUsbDevice(device.deviceId) },
            onDismiss = { serialDialogDevice = null },
            onSendToInference = { prompt ->
                onSendToInference(prompt)
                serialDialogDevice = null
            },
        )
    }

    rawDialogDevice?.let { device ->
        RawEndpointDialog(
            device = device,
            onDismiss = { rawDialogDevice = null },
            onExecute = { option, payload ->
                rawDialogDevice = null
                val action = {
                    runProbe(device.deviceId) {
                        engine.rawTransfer(
                            device = it,
                            configurationId = option.configurationId,
                            interfaceId = option.interfaceId,
                            alternateSetting = option.alternateSetting,
                            endpointAddress = option.endpoint.address,
                            directionIn = option.endpoint.direction.equals("IN", ignoreCase = true),
                            payload = payload,
                        )
                    }
                }
                if (option.interfaceClass and 0xFF == 0x03) {
                    val granted = ContextCompat.checkSelfPermission(context, DeclaredPermissions.ACCESS_HID) ==
                        PackageManager.PERMISSION_GRANTED
                    if (hidPermissionRequired(Build.VERSION.SDK_INT, granted)) {
                        pendingHidAction = action
                        hidPermissionLauncher.launch(DeclaredPermissions.ACCESS_HID)
                    } else {
                        action()
                    }
                } else {
                    action()
                }
            },
            onExecuteControlIn = { request ->
                rawDialogDevice = null
                runProbe(device.deviceId) { engine.controlTransferIn(it, request) }
            },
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
    onLiveSerial: () -> Unit,
    onHidMonitor: () -> Unit,
    onInquireMassStorage: () -> Unit,
    onRawEndpoint: () -> Unit,
    onDumpRawDescriptors: () -> Unit,
    onSendDescriptors: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    var expanded by rememberSaveable(device.deviceId) { mutableStateOf(true) }
    var copied by rememberSaveable(device.deviceId) { mutableStateOf(false) }
    val descriptorTree = remember(device) { formatUsbDeviceTree(device) }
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
                ProbeStatusPill(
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

            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("RE Probe 8 USB descriptors", descriptorTree),
                        )
                        copied = true
                    },
                ) {
                    Text(
                        text = if (copied) "COPIED" else "COPY",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                TextButton(onClick = onSendDescriptors) {
                    Text(
                        text = "SEND DESCRIPTORS TO INFERENCE",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Crimson,
                    )
                }
            }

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
            } else {
                if (hasCdc || hasHid || hasMassStorage) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (hasCdc) {
                            TextButton(onClick = onLiveSerial, enabled = !isProbing) {
                                Text(
                                    text = "LIVE SERIAL",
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
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    TextButton(onClick = onDumpRawDescriptors, enabled = !isProbing) {
                        Text(
                            text = "DUMP RAW DESCRIPTORS",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                    }
                    TextButton(onClick = onRawEndpoint, enabled = !isProbing) {
                        Text(
                            text = "RAW ENDPOINT WORKBENCH",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }
                }
                if (!hasCdc && !hasHid && !hasMassStorage && !hasRawEndpoint) {
                    Text(
                        text = "Only the default control endpoint (EP0) is exposed; use CONTROL IN to read descriptors or vendor control registers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
                if (isProbing) {
                    Text(
                        text = "PROBE IN PROGRESS…",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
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
                        text = descriptorTree,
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

private data class RawEndpointOption(
    val configurationId: Int,
    val interfaceId: Int,
    val interfaceClass: Int,
    val alternateSetting: Int,
    val endpoint: UsbEndpointDescriptor,
) {
    val key: String
        get() = "$configurationId:$interfaceId:$alternateSetting:${endpoint.address}"
}

private fun rawEndpointOptions(device: UsbDeviceDescriptor): List<RawEndpointOption> =
    device.configurations.flatMap { configuration ->
        configuration.interfaces.flatMap { usbInterface ->
            usbInterface.endpoints
                .filter(RawTransfer::isSupportedEndpoint)
                .map { endpoint ->
                    RawEndpointOption(
                        configurationId = configuration.id,
                        interfaceId = usbInterface.id,
                        interfaceClass = usbInterface.classCode,
                        alternateSetting = usbInterface.alternateSetting,
                        endpoint = endpoint,
                    )
                }
        }
    }
@Composable
private fun RawDescriptorsDialog(
    state: RawDescriptorDialogState,
    onDismiss: () -> Unit,
    onSaveToLocker: () -> Boolean,
    onOpenInRe: () -> Unit,
    onSendToInference: () -> Unit,
) {
    var savedMessage by remember(state) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "RAW USB DESCRIPTORS",
                style = MaterialTheme.typography.labelLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = "${state.deviceName} · ${state.vidPid} · ${state.bytes.size} BYTES",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(8.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(6.dp),
                    color = ReProbeColors.Charcoal,
                    border = BorderStroke(1.dp, ReProbeColors.Border),
                ) {
                    Column(modifier = Modifier.padding(9.dp)) {
                        state.lines.forEach { line ->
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
                savedMessage?.let { message ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(
                        onClick = {
                            savedMessage = if (onSaveToLocker()) {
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
                    TextButton(onClick = onOpenInRe) {
                        Text(
                            text = "OPEN IN RE",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = onSendToInference) {
                        Text(
                            text = "SEND TO INFERENCE",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Crimson,
                        )
                    }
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

private fun parseEp0Request(
    requestTypeText: String,
    bRequestText: String,
    wValueText: String,
    wIndexText: String,
    wLengthText: String,
): Result<Ep0ControlInRequest> {
    val requestType = RawTransfer.parseControlNumber(requestTypeText).getOrElse { return Result.failure(it) }
    val bRequest = RawTransfer.parseControlNumber(bRequestText).getOrElse { return Result.failure(it) }
    val wValue = RawTransfer.parseControlNumber(wValueText).getOrElse { return Result.failure(it) }
    val wIndex = RawTransfer.parseControlNumber(wIndexText).getOrElse { return Result.failure(it) }
    val wLength = RawTransfer.parseControlNumber(wLengthText).getOrElse { return Result.failure(it) }
    return RawTransfer.validateControlIn(
        Ep0ControlInRequest(
            bmRequestType = requestType,
            bRequest = bRequest,
            wValue = wValue,
            wIndex = wIndex,
            wLength = wLength,
        ),
    )
}

private fun hexField(value: Int, digits: Int): String =
    "0x" + value.toString(16).uppercase().padStart(digits, '0')

@Composable
private fun RawEndpointDialog(
    device: UsbDeviceDescriptor,
    onDismiss: () -> Unit,
    onExecute: (RawEndpointOption, ByteArray) -> Unit,
    onExecuteControlIn: (Ep0ControlInRequest) -> Unit,
) {
    val options = remember(device.deviceId, device) { rawEndpointOptions(device) }
    var tab by rememberSaveable(device.deviceId) { mutableStateOf("ENDPOINT") }
    var selectedKey by rememberSaveable(device.deviceId) { mutableStateOf<String?>(null) }
    var payloadText by rememberSaveable(device.deviceId) { mutableStateOf("") }
    var receiveLengthText by rememberSaveable(device.deviceId) { mutableStateOf("64") }
    var confirmed by rememberSaveable(device.deviceId) { mutableStateOf(false) }
    var error by remember(device.deviceId) { mutableStateOf<String?>(null) }
    val selected = options.firstOrNull { option -> option.key == selectedKey }

    var requestTypeText by rememberSaveable(device.deviceId) { mutableStateOf("0x80") }
    var bRequestText by rememberSaveable(device.deviceId) { mutableStateOf("0x06") }
    var wValueText by rememberSaveable(device.deviceId) { mutableStateOf("0x0100") }
    var wIndexText by rememberSaveable(device.deviceId) { mutableStateOf("0x0000") }
    var wLengthText by rememberSaveable(device.deviceId) { mutableStateOf("18") }
    var confirmedIn by rememberSaveable(device.deviceId) { mutableStateOf(false) }
    var errorIn by remember(device.deviceId) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "USB RAW WORKBENCH",
                style = MaterialTheme.typography.labelLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ProbeChoiceChip(
                        text = "RAW ENDPOINT",
                        selected = tab == "ENDPOINT",
                        onClick = {
                            tab = "ENDPOINT"
                            error = null
                        },
                    )
                    ProbeChoiceChip(
                        text = "CONTROL IN (EP0)",
                        selected = tab == "CONTROL",
                        onClick = {
                            tab = "CONTROL"
                            errorIn = null
                        },
                    )
                }
                Spacer(Modifier.height(8.dp))

                if (tab == "ENDPOINT") {
                    Text(
                        text = "Manual, one-shot USB transfer. Bulk/interrupt only. A failed or timed-out transfer is aborted; no retries are automatic.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    if (options.isEmpty()) {
                        Text(
                            text = "No bulk/interrupt endpoints are exposed by this device. Use CONTROL IN (EP0) instead.",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                    }
                    options.forEach { option ->
                        val key = option.key
                        val isSelected = key == selectedKey
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp)
                                .clickable {
                                    if (selectedKey != key) {
                                        selectedKey = key
                                        confirmed = false
                                        error = null
                                    }
                                },
                            shape = RoundedCornerShape(6.dp),
                            color = if (isSelected) {
                                ReProbeColors.CrimsonDim.copy(alpha = 0.45f)
                            } else {
                                ReProbeColors.Charcoal
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) ReProbeColors.Crimson else ReProbeColors.Border,
                            ),
                        ) {
                            Column(modifier = Modifier.padding(9.dp)) {
                                Text(
                                    text = "CFG ${option.configurationId} · IF ${option.interfaceId} ALT " +
                                        "${option.alternateSetting} · EP 0x" +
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
                                    confirmed = false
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
                                    confirmed = false
                                    error = null
                                },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = {
                                    Text("HEX PAYLOAD (OUT)", style = MaterialTheme.typography.labelSmall)
                                },
                            )
                        }
                    } else if (options.isNotEmpty()) {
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
                } else {
                    Text(
                        text = "Read-only control IN request. bmRequestType bit 7 must be 1; OUT, no-data, and malformed requests are rejected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "REQUEST TYPE",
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
                        listOf("0x80" to "STD 0x80", "0xA1" to "CLASS 0xA1", "0xC0" to "VENDOR 0xC0")
                            .forEach { (value, label) ->
                                ProbeChoiceChip(
                                    text = label,
                                    selected = requestTypeText.equals(value, ignoreCase = true),
                                    onClick = {
                                        requestTypeText = value
                                        confirmedIn = false
                                        errorIn = null
                                    },
                                )
                            }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = requestTypeText,
                        onValueChange = {
                            requestTypeText = it
                            confirmedIn = false
                            errorIn = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("bmRequestType", style = MaterialTheme.typography.labelSmall) },
                    )
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = bRequestText,
                        onValueChange = {
                            bRequestText = it
                            confirmedIn = false
                            errorIn = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("bRequest", style = MaterialTheme.typography.labelSmall) },
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = wValueText,
                            onValueChange = {
                                wValueText = it
                                confirmedIn = false
                                errorIn = null
                            },
                            modifier = Modifier.weight(0.5f),
                            singleLine = true,
                            label = { Text("wValue", style = MaterialTheme.typography.labelSmall) },
                        )
                        OutlinedTextField(
                            value = wIndexText,
                            onValueChange = {
                                wIndexText = it
                                confirmedIn = false
                                errorIn = null
                            },
                            modifier = Modifier.weight(0.5f),
                            singleLine = true,
                            label = { Text("wIndex", style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = wLengthText,
                        onValueChange = {
                            wLengthText = it
                            confirmedIn = false
                            errorIn = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("wLength (1..4096)", style = MaterialTheme.typography.labelSmall) },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "QUICK PRESETS",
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
                        RawTransfer.controlInPresets().forEach { preset ->
                            ProbeChoiceChip(
                                text = preset.label,
                                selected = false,
                                onClick = {
                                    requestTypeText = hexField(preset.request.bmRequestType, 2)
                                    bRequestText = hexField(preset.request.bRequest, 2)
                                    wValueText = hexField(preset.request.wValue, 4)
                                    wIndexText = hexField(preset.request.wIndex, 4)
                                    wLengthText = preset.request.wLength.toString()
                                    confirmedIn = false
                                    errorIn = null
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = confirmedIn,
                            onCheckedChange = { confirmedIn = it },
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "I understand this is a read-only EP0 IN control transfer.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ReProbeColors.TextSecondary,
                        )
                    }
                    if (errorIn != null) {
                        Text(
                            text = "ERROR // $errorIn",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Danger,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = if (tab == "ENDPOINT") confirmed && selected != null else confirmedIn,
                onClick = {
                    if (tab == "ENDPOINT") {
                        val option = selected ?: return@TextButton
                        if (option.endpoint.direction.equals("IN", ignoreCase = true)) {
                            val length = receiveLengthText.toIntOrNull()
                            if (length == null || length !in 1..65_536) {
                                error = "Receive length must be 1..65536 bytes."
                            } else {
                                onExecute(option, ByteArray(length))
                            }
                        } else {
                            val parsed = RawTransfer.parseHexPayload(payloadText)
                            parsed.fold(
                                onSuccess = { bytes ->
                                    if (bytes.isEmpty()) {
                                        error = "OUT payload is empty."
                                    } else {
                                        onExecute(option, bytes)
                                    }
                                },
                                onFailure = { error = it.message ?: "Invalid hex payload." },
                            )
                        }
                    } else {
                        parseEp0Request(
                            requestTypeText = requestTypeText,
                            bRequestText = bRequestText,
                            wValueText = wValueText,
                            wIndexText = wIndexText,
                            wLengthText = wLengthText,
                        ).fold(
                            onSuccess = { request -> onExecuteControlIn(request) },
                            onFailure = { errorIn = it.message ?: "Invalid control request." },
                        )
                    }
                },
            ) {
                Text(
                    text = if (tab == "ENDPOINT") "EXECUTE" else "EXECUTE CONTROL IN",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", style = MaterialTheme.typography.labelSmall)
            }
        },
    )
}

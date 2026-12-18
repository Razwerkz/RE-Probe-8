package com.redline.reprobe8.usb

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.Build
import com.redline.reprobe8.plugin.DeclaredPermissions
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun hidPermissionRequired(sdkInt: Int, permissionGranted: Boolean): Boolean =
    sdkInt >= 37 && !permissionGranted

internal fun shouldAttemptConfigurationSelection(configurationCount: Int): Boolean =
    configurationCount > 1

internal fun configurationSelectionIsFatal(
    attempted: Boolean,
    selected: Boolean,
    isDefaultConfiguration: Boolean,
): Boolean = attempted && !selected && !isDefaultConfiguration

internal fun alternateSettingSelectionIsFatal(alternateSetting: Int, selected: Boolean): Boolean =
    alternateSetting != 0 && !selected

internal fun isTargetConfigurationActive(
    targetConfigurationId: Int,
    targetConfigurationIndex: Int,
    activeConfigurationId: Int?,
): Boolean = if (activeConfigurationId != null) {
    activeConfigurationId == targetConfigurationId
} else {
    // Android exposes no active-configuration getter; fall back to descriptor
    // index 0 as the default configuration when GET_CONFIGURATION is unavailable.
    targetConfigurationIndex == 0
}

internal fun hidRawTransferDenied(
    sdkInt: Int,
    permissionGranted: Boolean,
    interfaceClass: Int,
): Boolean = (interfaceClass and 0xFF) == 0x03 && hidPermissionRequired(sdkInt, permissionGranted)

internal class QueuedRequestLifecycle {
    var queued: Boolean = false
        private set

    fun onQueued() {
        queued = true
    }

    fun onCompleted(matches: Boolean) {
        if (matches) queued = false
    }

    fun requiresCancel(): Boolean = queued
}

internal fun cdcTimeoutMessage(timeoutMs: Int, vendorBridge: Boolean): String =
    if (vendorBridge) {
        "No CDC data received within ${timeoutMs}ms. Vendor UART bridges (CH340/CP210x) may " +
            "require vendor-specific baud/line initialization before emitting RX data."
    } else {
        "No CDC data received within ${timeoutMs}ms."
    }

/**
 * Permission-gated, user-initiated USB class probes. Every probe opens one
 * device, claims one interface, performs one bounded read-only operation, then
 * releases the interface and closes the connection.
 */
sealed interface SerialOpenResult {
    data class Ready(
        val session: UsbSerialSession,
        val summary: List<String>,
    ) : SerialOpenResult

    data class Failure(val message: String) : SerialOpenResult
}

sealed interface RawDescriptorResult {
    data class Success(
        val bytes: ByteArray,
        val lines: List<String>,
    ) : RawDescriptorResult

    data class Failure(val message: String) : RawDescriptorResult
}

/**
 * Open, bounded read/write handle to a CDC-ACM or vendor UART bridge. The
 * session owns the connection and releases every claimed interface on close.
 */
class UsbSerialSession internal constructor(
    private val connection: UsbDeviceConnection,
    private val claimedInterfaces: List<UsbInterface>,
    private val input: UsbEndpoint,
    private val output: UsbEndpoint?,
    val deviceLabel: String,
    val baudRate: Int,
    val dataInterfaceId: Int,
    val controlInterfaceId: Int,
) {
    @Volatile
    private var closed = false

    val isOpen: Boolean get() = !closed
    val canWrite: Boolean get() = output != null

    /**
     * Reads one bulk-IN chunk. An empty array means timeout or closed session;
     * callers poll until cancelled or stopped.
     */
    fun read(timeoutMs: Int = 200): ByteArray {
        if (closed) return ByteArray(0)
        val buffer = ByteArray(input.maxPacketSize.coerceAtLeast(64))
        val read = try {
            connection.bulkTransfer(input, buffer, buffer.size, timeoutMs)
        } catch (_: Exception) {
            -1
        }
        return if (read > 0) buffer.copyOf(read) else ByteArray(0)
    }

    fun write(payload: ByteArray, timeoutMs: Int = 1_000): Int {
        if (closed || output == null || payload.isEmpty()) return -1
        return try {
            connection.bulkTransfer(output, payload, payload.size, timeoutMs)
        } catch (_: Exception) {
            -1
        }
    }

    fun close() {
        if (closed) return
        closed = true
        claimedInterfaces.forEach { usbInterface ->
            try {
                connection.releaseInterface(usbInterface)
            } catch (_: Exception) {
                // The device may already be gone.
            }
        }
        try {
            connection.close()
        } catch (_: Exception) {
            // Closing a detached device is best-effort.
        }
    }
}

class UsbProbeEngine(private val context: Context) {

    sealed interface ProbeResult {
        data class Success(val title: String, val lines: List<String>) : ProbeResult
        data class Failure(val message: String) : ProbeResult
    }

    suspend fun readRawDescriptors(device: UsbDevice): RawDescriptorResult =
        withContext(Dispatchers.IO) {
            val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
                ?: return@withContext RawDescriptorResult.Failure("USB service unavailable.")
            if (!manager.hasPermission(device)) {
                return@withContext RawDescriptorResult.Failure(
                    "USB access has not been granted for this device.",
                )
            }
            val connection = try {
                manager.openDevice(device)
            } catch (_: Exception) {
                null
            } ?: return@withContext RawDescriptorResult.Failure("Could not open USB device.")
            try {
                val raw = try {
                    connection.rawDescriptors
                } catch (_: Exception) {
                    null
                }
                when {
                    raw == null -> RawDescriptorResult.Failure(
                        "Raw USB descriptors are not exposed by this device.",
                    )

                    raw.isEmpty() -> RawDescriptorResult.Failure(
                        "USB device returned no raw descriptors.",
                    )

                    else -> RawDescriptorResult.Success(
                        bytes = raw.copyOf(),
                        lines = formatUsbRawDescriptorReport(raw),
                    )
                }
            } finally {
                try {
                    connection.close()
                } catch (_: Exception) {
                    // Closing a detached device is best-effort.
                }
            }
        }

    suspend fun controlTransferIn(
        device: UsbDevice,
        request: Ep0ControlInRequest,
        timeoutMs: Int = 2_000,
    ): ProbeResult = withContext(Dispatchers.IO) {
        val validated = RawTransfer.validateControlIn(request).getOrElse { error ->
            return@withContext ProbeResult.Failure(
                error.message ?: "Invalid control request.",
            )
        }
        probe(device) { connection ->
            val buffer = ByteArray(validated.wLength)
            val read = try {
                connection.controlTransfer(
                    validated.bmRequestType,
                    validated.bRequest,
                    validated.wValue,
                    validated.wIndex,
                    buffer,
                    buffer.size,
                    timeoutMs,
                )
            } catch (_: Exception) {
                -1
            }
            if (read < 0) {
                ProbeResult.Failure("EP0 CONTROL IN failed or timed out after ${timeoutMs}ms.")
            } else {
                ProbeResult.Success(
                    title = "EP0 CONTROL IN",
                    lines = buildList {
                        add(
                            String.format(
                                Locale.US,
                                "Request type: 0x%02X · bRequest: 0x%02X",
                                validated.bmRequestType,
                                validated.bRequest,
                            ),
                        )
                        add(
                            String.format(
                                Locale.US,
                                "wValue: 0x%04X · wIndex: 0x%04X · wLength: %d",
                                validated.wValue,
                                validated.wIndex,
                                validated.wLength,
                            ),
                        )
                        add("Received: $read bytes")
                        if (read > 0) {
                            add("Hex: ${buffer.copyOf(read).toHex()}")
                        } else {
                            add("No data returned.")
                        }
                        add("Read-only: IN control transfer only; no OUT data was sent.")
                    },
                )
            }
        }
    }

    suspend fun openSerialSession(
        device: UsbDevice,
        baudRate: Int = UsbSerialDriver.DEFAULT_BAUD_RATE,
    ): SerialOpenResult = withContext(Dispatchers.IO) {
        if (!UsbSerialDriver.isSupportedBaud(baudRate)) {
            return@withContext SerialOpenResult.Failure(
                "Unsupported baud rate $baudRate. Choose ${UsbSerialDriver.SUPPORTED_BAUDS.joinToString(", ")}.",
            )
        }
        val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return@withContext SerialOpenResult.Failure("USB service unavailable.")
        if (!manager.hasPermission(device)) {
            return@withContext SerialOpenResult.Failure("USB access has not been granted for this device.")
        }
        val connection = try {
            manager.openDevice(device)
        } catch (_: Exception) {
            null
        } ?: return@withContext SerialOpenResult.Failure("Could not open USB device.")
        val cdcDataInterface = findInterface(device, 0x0A)
        val vendorBridge = cdcDataInterface == null
        val dataInterface = cdcDataInterface
            ?: findVendorSerialInterface(device)
        if (dataInterface == null) {
            closeConnectionQuietly(connection)
            return@withContext SerialOpenResult.Failure(
                "No CDC data interface (class 0x0A) or supported UART bridge found.",
            )
        }
        val input = bulkInputEndpoint(dataInterface)
        if (input == null) {
            closeConnectionQuietly(connection)
            return@withContext SerialOpenResult.Failure("No bulk IN endpoint on the serial data interface.")
        }
        val output = bulkOutputEndpoint(dataInterface)
        val communication = findInterface(device, 0x02)?.takeIf { it.id != dataInterface.id }
        if (!claim(connection, dataInterface)) {
            closeConnectionQuietly(connection)
            return@withContext SerialOpenResult.Failure("Could not claim the serial data interface.")
        }
        val claimed = mutableListOf(dataInterface)
        if (communication != null && claim(connection, communication)) {
            claimed += communication
        }
        val commandInterfaceId = communication?.id ?: dataInterface.id
        val commands = UsbSerialDriver.initCommands(
            vendorId = device.vendorId,
            interfaceClass = dataInterface.interfaceClass,
            interfaceId = commandInterfaceId,
            baudRate = baudRate,
        )
        val accepted = applySerialInit(connection, commands)
        val label = device.productName ?: device.deviceName
        val session = UsbSerialSession(
            connection = connection,
            claimedInterfaces = claimed,
            input = input,
            output = output,
            deviceLabel = label,
            baudRate = baudRate,
            dataInterfaceId = dataInterface.id,
            controlInterfaceId = commandInterfaceId,
        )
        SerialOpenResult.Ready(
            session = session,
            summary = listOf(
                "Device: $label",
                "Data interface: ${dataInterface.id}",
                "Endpoint: ${endpointLabel(input)}",
                "Control interface: $commandInterfaceId",
                "Driver: ${serialDriverLabel(device.vendorId, dataInterface.interfaceClass, vendorBridge)}",
                "Baud: $baudRate 8N1",
                "Init commands: $accepted/${commands.size} accepted",
                "TX: ${if (output != null) "bulk OUT available (ARM TX to send)" else "no bulk OUT endpoint"}",
                "Read-only RX monitor by default.",
            ),
        )
    }

    suspend fun monitorHid(device: UsbDevice, timeoutMs: Int = 2_000): ProbeResult =
        withContext(Dispatchers.IO) {
            val hidGranted = context.checkSelfPermission(DeclaredPermissions.ACCESS_HID) ==
                PackageManager.PERMISSION_GRANTED
            if (hidPermissionRequired(Build.VERSION.SDK_INT, hidGranted)) {
                return@withContext ProbeResult.Failure(
                    "Android 17 requires the ACCESS_HID permission before monitoring HID devices.",
                )
            }
            probe(device) { connection ->
                val hidInterface = findInterface(device, 0x03)
                    ?: return@probe ProbeResult.Failure("No HID interface (class 0x03) found.")
                val input = interruptInEndpoint(hidInterface)
                    ?: return@probe ProbeResult.Failure("No interrupt IN endpoint on the HID interface.")
                if (!claim(connection, hidInterface)) {
                    return@probe ProbeResult.Failure("Could not claim HID interface.")
                }
                try {
                    val buffer = ByteArray(input.maxPacketSize.coerceAtLeast(8))
                    val read = transfer(connection, input, buffer, offset = 0, length = buffer.size, timeoutMs = timeoutMs)
                    if (read <= 0) {
                        ProbeResult.Failure("No HID input report received within ${timeoutMs}ms.")
                    } else {
                        ProbeResult.Success(
                            title = "HID INPUT MONITOR",
                            lines = listOf(
                                "Device: ${device.productName ?: device.deviceName}",
                                "HID interface: ${hidInterface.id}",
                                "Endpoint: ${endpointLabel(input)}",
                                "Report: $read bytes",
                                "Hex: ${buffer.copyOf(read).toHex()}",
                                "Read-only: no output report was sent.",
                            ),
                        )
                    }
                } finally {
                    try {
                        connection.releaseInterface(hidInterface)
                    } catch (_: Exception) {
                        // The device may already be gone.
                    }
                }
            }
        }

    suspend fun inquireMassStorage(device: UsbDevice, timeoutMs: Int = 2_000): ProbeResult =
        withContext(Dispatchers.IO) {
            probe(device) { connection ->
                val storageInterface = findInterface(device, 0x08)
                    ?: return@probe ProbeResult.Failure("No Mass Storage interface (class 0x08) found.")
                val (input, output) = bulkEndpoints(storageInterface)
                    ?: return@probe ProbeResult.Failure("No bulk endpoints on the Mass Storage interface.")
                if (!claim(connection, storageInterface)) {
                    return@probe ProbeResult.Failure("Could not claim Mass Storage interface.")
                }
                try {
                    val inquiryTag = (System.nanoTime() and 0x7FFFFFFF).toInt()
                    val inquiryCsw = runBotCommand(
                        connection,
                        input,
                        output,
                        MassStorageProtocol.buildInquiryCbw(inquiryTag),
                        expectedTag = inquiryTag,
                        dataLength = 36,
                        timeoutMs = timeoutMs,
                    ) ?: return@probe ProbeResult.Failure("INQUIRY transport failed.")
                    if (inquiryCsw.second.status != 0) {
                        return@probe ProbeResult.Failure("INQUIRY failed with CSW status ${inquiryCsw.second.status}.")
                    }
                    val inquiry = MassStorageProtocol.parseInquiryWithResidue(
                        inquiryCsw.first,
                        inquiryCsw.second.residue,
                    ) ?: return@probe ProbeResult.Failure("Could not parse INQUIRY response.")
                    val capacity = try {
                        val capacityTag = (System.nanoTime() and 0x7FFFFFFF).toInt()
                        val capacityCsw = runBotCommand(
                            connection,
                            input,
                            output,
                            MassStorageProtocol.buildReadCapacityCbw(capacityTag),
                            expectedTag = capacityTag,
                            dataLength = 8,
                            timeoutMs = timeoutMs,
                        )
                        if (capacityCsw == null || capacityCsw.second.status != 0) {
                            null
                        } else {
                            runCatching { MassStorageProtocol.parseReadCapacity(capacityCsw.first) }.getOrNull()
                        }
                    } catch (_: Exception) {
                        null
                    }
                    ProbeResult.Success(
                        title = "MASS STORAGE READ-ONLY PROBE",
                        lines = formatMassStorageProbeLines(
                            deviceLabel = device.productName ?: device.deviceName,
                            inquiry = inquiry,
                            capacity = capacity,
                        ),
                    )
                } finally {
                    try {
                        connection.releaseInterface(storageInterface)
                    } catch (_: Exception) {
                        // The device may already be gone.
                    }
                }
            }
        }

    suspend fun rawTransfer(
        device: UsbDevice,
        configurationId: Int,
        interfaceId: Int,
        alternateSetting: Int,
        endpointAddress: Int,
        directionIn: Boolean,
        payload: ByteArray,
        timeoutMs: Int = 2_000,
    ): ProbeResult = withContext(Dispatchers.IO) {
        probe(device) { connection ->
            val match = findEndpoint(
                device = device,
                configurationId = configurationId,
                interfaceId = interfaceId,
                alternateSetting = alternateSetting,
                endpointAddress = endpointAddress,
            )
                ?: return@probe ProbeResult.Failure(
                    "Endpoint 0x${endpointAddress.toString(16).uppercase()} was not found on " +
                        "configuration $configurationId interface $interfaceId alt $alternateSetting.",
                )
            val usbInterface = match.usbInterface
            val endpoint = match.endpoint
            val actualIn = endpoint.direction == UsbConstants.USB_DIR_IN
            if (actualIn != directionIn) {
                return@probe ProbeResult.Failure("Endpoint direction does not match the transfer request.")
            }
            if (endpoint.type != UsbConstants.USB_ENDPOINT_XFER_BULK &&
                endpoint.type != UsbConstants.USB_ENDPOINT_XFER_INT
            ) {
                return@probe ProbeResult.Failure("Only bulk and interrupt endpoints are supported.")
            }
            if (!directionIn && payload.isEmpty()) {
                return@probe ProbeResult.Failure("Raw OUT payload is empty.")
            }
            if (usbInterface.interfaceClass and 0xFF == 0x03) {
                val hidGranted = context.checkSelfPermission(DeclaredPermissions.ACCESS_HID) ==
                    PackageManager.PERMISSION_GRANTED
                if (hidRawTransferDenied(Build.VERSION.SDK_INT, hidGranted, usbInterface.interfaceClass)) {
                    return@probe ProbeResult.Failure(
                        "Android 17 requires the ACCESS_HID permission before raw HID transfers.",
                    )
                }
            }
            val attemptConfiguration = shouldAttemptConfigurationSelection(device.configurationCount)
            val configurationSelected = if (attemptConfiguration) {
                try {
                    connection.setConfiguration(match.configuration)
                } catch (_: Exception) {
                    false
                }
            } else {
                true
            }
            val isDefaultConfiguration = if (attemptConfiguration && !configurationSelected) {
                isTargetConfigurationActive(
                    targetConfigurationId = configurationId,
                    targetConfigurationIndex = match.configurationIndex,
                    activeConfigurationId = readActiveConfigurationId(connection, timeoutMs),
                )
            } else {
                false
            }
            if (
                configurationSelectionIsFatal(
                    attempted = attemptConfiguration,
                    selected = configurationSelected,
                    isDefaultConfiguration = isDefaultConfiguration,
                )
            ) {
                return@probe ProbeResult.Failure(
                    "Could not select configuration $configurationId for interface $interfaceId.",
                )
            }
            if (!claim(connection, usbInterface)) {
                return@probe ProbeResult.Failure("Could not claim interface ${usbInterface.id}.")
            }
            try {
                val selected = try {
                    connection.setInterface(usbInterface)
                } catch (_: Exception) {
                    false
                }
                if (alternateSettingSelectionIsFatal(usbInterface.alternateSetting, selected)) {
                    return@probe ProbeResult.Failure(
                        "Could not select alternate setting ${usbInterface.alternateSetting} " +
                            "for interface ${usbInterface.id}.",
                    )
                }
                val buffer = if (directionIn) ByteArray(payload.size.coerceIn(1, 65_536)) else payload
                val transferred = transfer(connection, endpoint, buffer, offset = 0, length = buffer.size, timeoutMs = timeoutMs)
                if (transferred < 0) {
                    ProbeResult.Failure("Raw transfer failed or timed out after ${timeoutMs}ms.")
                } else if (directionIn) {
                    ProbeResult.Success(
                        title = "RAW ENDPOINT WORKBENCH",
                        lines = listOf(
                            "Interface: ${usbInterface.id}",
                            "Endpoint: ${endpointLabel(endpoint)}",
                            "Direction: IN",
                            "Received: $transferred bytes",
                            "Hex: ${buffer.copyOf(transferred).toHex()}",
                        ),
                    )
                } else {
                    ProbeResult.Success(
                        title = "RAW ENDPOINT WORKBENCH",
                        lines = listOf(
                            "Interface: ${usbInterface.id}",
                            "Endpoint: ${endpointLabel(endpoint)}",
                            "Direction: OUT",
                            "Sent: $transferred bytes",
                            "Hex: ${payload.copyOf(transferred).toHex()}",
                        ),
                    )
                }
            } finally {
                try {
                    connection.releaseInterface(usbInterface)
                } catch (_: Exception) {
                    // The device may already be gone.
                }
            }
        }
    }

    private inline fun probe(
        device: UsbDevice,
        block: (UsbDeviceConnection) -> ProbeResult,
    ): ProbeResult {
        val manager = context.getSystemService(Context.USB_SERVICE) as? UsbManager
            ?: return ProbeResult.Failure("USB service unavailable.")
        if (!manager.hasPermission(device)) {
            return ProbeResult.Failure("USB access has not been granted for this device.")
        }
        val connection = manager.openDevice(device)
            ?: return ProbeResult.Failure("Could not open USB device.")
        return try {
            runCatching { block(connection) }
                .getOrElse { error ->
                    ProbeResult.Failure(error.message ?: error::class.simpleName ?: "USB probe failed.")
                }
        } finally {
            try {
                connection.close()
            } catch (_: Exception) {
                // Closing a detached device is best-effort.
            }
        }
    }

    private fun runBotCommand(
        connection: UsbDeviceConnection,
        input: UsbEndpoint,
        output: UsbEndpoint,
        cbw: ByteArray,
        expectedTag: Int,
        dataLength: Int,
        timeoutMs: Int,
    ): Pair<ByteArray, MscCsw>? {
        if (connection.bulkTransfer(output, cbw, cbw.size, timeoutMs) != cbw.size) return null
        val data = readDataPhase(connection, input, dataLength, timeoutMs) ?: return null
        val cswBytes = readExactly(connection, input, 13, timeoutMs) ?: return null
        val csw = runCatching {
            MassStorageProtocol.parseCsw(cswBytes, expectedTag = expectedTag)
        }.getOrNull() ?: return null
        return data to csw
    }

    private fun claim(connection: UsbDeviceConnection, usbInterface: UsbInterface): Boolean =
        connection.claimInterface(usbInterface, false) ||
            connection.claimInterface(usbInterface, true)

    private fun applySerialInit(
        connection: UsbDeviceConnection,
        commands: List<UsbSerialCommand>,
    ): Int {
        var accepted = 0
        commands.forEach { command ->
            val result = try {
                connection.controlTransfer(
                    command.bmRequestType,
                    command.bRequest,
                    command.wValue,
                    command.wIndex,
                    command.data,
                    command.data?.size ?: 0,
                    1_000,
                )
            } catch (_: Exception) {
                -1
            }
            if (result >= 0) accepted += 1
        }
        return accepted
    }

    private fun serialDriverLabel(
        vendorId: Int,
        interfaceClass: Int,
        vendorBridge: Boolean,
    ): String = when {
        interfaceClass and 0xFF == 0x0A -> "CDC-ACM"
        vendorId and 0xFFFF == 0x1A86 -> "WCH CH340/CH341"
        vendorId and 0xFFFF == 0x10C4 -> "Silicon Labs CP210x"
        vendorId and 0xFFFF == 0x0403 -> "FTDI"
        vendorId and 0xFFFF == 0x067B -> "Prolific PL2303"
        vendorBridge -> "vendor bridge fallback"
        else -> "CDC-ACM fallback"
    }

    private fun closeConnectionQuietly(connection: UsbDeviceConnection) {
        try {
            connection.close()
        } catch (_: Exception) {
            // Closing a detached device is best-effort.
        }
    }

    private fun bulkOutputEndpoint(usbInterface: UsbInterface): UsbEndpoint? {
        for (index in 0 until usbInterface.endpointCount) {
            val endpoint = runCatching { usbInterface.getEndpoint(index) }.getOrNull() ?: continue
            if (endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                endpoint.direction == UsbConstants.USB_DIR_OUT
            ) {
                return endpoint
            }
        }
        return null
    }

    private fun transfer(
        connection: UsbDeviceConnection,
        endpoint: UsbEndpoint,
        buffer: ByteArray,
        offset: Int,
        length: Int,
        timeoutMs: Int,
    ): Int {
        if (endpoint.type != UsbConstants.USB_ENDPOINT_XFER_INT) {
            return connection.bulkTransfer(endpoint, buffer, offset, length, timeoutMs)
        }
        val request = UsbRequest()
        val requestLifecycle = QueuedRequestLifecycle()
        return try {
            if (!request.initialize(connection, endpoint)) return -1
            val byteBuffer = if (endpoint.direction == UsbConstants.USB_DIR_IN) {
                ByteBuffer.allocate(length)
            } else {
                ByteBuffer.wrap(buffer, offset, length)
            }
            if (!request.queue(byteBuffer)) return -1
            requestLifecycle.onQueued()
            val completed = try {
                connection.requestWait(timeoutMs.toLong())
            } catch (_: TimeoutException) {
                return -1
            }
            if (completed !== request) return -1
            requestLifecycle.onCompleted(matches = true)
            if (endpoint.direction == UsbConstants.USB_DIR_IN) {
                // Android sets the IN buffer position to the number of bytes transferred.
                val received = byteBuffer.position().coerceIn(0, length)
                if (received > 0) {
                    byteBuffer.flip()
                    byteBuffer.get(buffer, offset, received)
                }
                received
            } else {
                length
            }
        } catch (_: Exception) {
            -1
        } finally {
            if (requestLifecycle.requiresCancel()) cancelQueuedRequest(request)
            try {
                request.close()
            } catch (_: Exception) {
                // Request cleanup is best-effort.
            }
        }
    }

    private fun readActiveConfigurationId(connection: UsbDeviceConnection, timeoutMs: Int): Int? {
        val buffer = ByteArray(1)
        val read = try {
            // Standard device GET_CONFIGURATION request (bRequest 0x08).
            connection.controlTransfer(0x80, 0x08, 0, 0, buffer, 1, timeoutMs)
        } catch (_: Exception) {
            -1
        }
        if (read < 1) return null
        return buffer[0].toInt() and 0xFF
    }

    private fun cancelQueuedRequest(request: UsbRequest) {
        try {
            request.cancel()
        } catch (_: Exception) {
            // Request cancellation cleanup is best-effort.
        }
    }

    private fun readDataPhase(
        connection: UsbDeviceConnection,
        endpoint: UsbEndpoint,
        length: Int,
        timeoutMs: Int,
    ): ByteArray? {
        if (length <= 0) return ByteArray(0)
        val result = ByteArray(length)
        var offset = 0
        var attempts = 0
        while (offset < length && attempts < 4) {
            val chunk = ByteArray(length - offset)
            val read = connection.bulkTransfer(endpoint, chunk, chunk.size, timeoutMs)
            if (read < 0) return null
            if (read == 0) break
            val copied = minOf(read, chunk.size)
            chunk.copyInto(result, offset, 0, copied)
            offset += copied
            attempts += 1
            // A short transfer ends the data phase; the next bytes are the CSW.
            if (copied < chunk.size) break
        }
        return result.copyOf(offset)
    }

    private fun readExactly(
        connection: UsbDeviceConnection,
        endpoint: UsbEndpoint,
        length: Int,
        timeoutMs: Int,
    ): ByteArray? {
        val result = ByteArray(length)
        var offset = 0
        var attempts = 0
        while (offset < length && attempts < 4) {
            val chunk = ByteArray(length - offset)
            val read = connection.bulkTransfer(endpoint, chunk, chunk.size, timeoutMs)
            if (read <= 0) return null
            chunk.copyInto(result, offset, 0, read)
            offset += read
            attempts += 1
        }
        return if (offset == length) result else null
    }

    private data class EndpointMatch(
        val configurationIndex: Int,
        val configuration: UsbConfiguration,
        val usbInterface: UsbInterface,
        val endpoint: UsbEndpoint,
    )

    private fun findEndpoint(
        device: UsbDevice,
        configurationId: Int,
        interfaceId: Int,
        alternateSetting: Int,
        endpointAddress: Int,
    ): EndpointMatch? {
        for (configurationIndex in 0 until device.configurationCount) {
            val configuration = runCatching { device.getConfiguration(configurationIndex) }.getOrNull() ?: continue
            if (configuration.id != configurationId) continue
            for (interfaceIndex in 0 until configuration.interfaceCount) {
                val usbInterface = runCatching { configuration.getInterface(interfaceIndex) }.getOrNull() ?: continue
                if (usbInterface.id != interfaceId || usbInterface.alternateSetting != alternateSetting) continue
                for (endpointIndex in 0 until usbInterface.endpointCount) {
                    val endpoint = runCatching { usbInterface.getEndpoint(endpointIndex) }.getOrNull() ?: continue
                    if (endpoint.address == endpointAddress) {
                        return EndpointMatch(
                            configurationIndex = configurationIndex,
                            configuration = configuration,
                            usbInterface = usbInterface,
                            endpoint = endpoint,
                        )
                    }
                }
            }
        }
        return null
    }

    private fun findInterface(device: UsbDevice, classCode: Int): UsbInterface? {
        for (configurationIndex in 0 until device.configurationCount) {
            val configuration = runCatching { device.getConfiguration(configurationIndex) }.getOrNull() ?: continue
            for (interfaceIndex in 0 until configuration.interfaceCount) {
                val usbInterface = runCatching { configuration.getInterface(interfaceIndex) }.getOrNull() ?: continue
                if (usbInterface.interfaceClass and 0xFF == classCode) return usbInterface
            }
        }
        return null
    }

    private fun findVendorSerialInterface(device: UsbDevice): UsbInterface? {
        if (!UsbClassRouter.isSerialBridgeVendor(device.vendorId)) return null
        for (configurationIndex in 0 until device.configurationCount) {
            val configuration = runCatching { device.getConfiguration(configurationIndex) }.getOrNull() ?: continue
            for (interfaceIndex in 0 until configuration.interfaceCount) {
                val usbInterface = runCatching { configuration.getInterface(interfaceIndex) }.getOrNull()
                    ?: continue
                if (usbInterface.interfaceClass and 0xFF == 0xFF &&
                    bulkInputEndpoint(usbInterface) != null
                ) {
                    return usbInterface
                }
            }
        }
        return null
    }

    private fun bulkInputEndpoint(usbInterface: UsbInterface): UsbEndpoint? {
        for (index in 0 until usbInterface.endpointCount) {
            val endpoint = runCatching { usbInterface.getEndpoint(index) }.getOrNull() ?: continue
            if (endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                endpoint.direction == UsbConstants.USB_DIR_IN
            ) {
                return endpoint
            }
        }
        return null
    }

    private fun bulkEndpoints(usbInterface: UsbInterface): Pair<UsbEndpoint, UsbEndpoint>? {
        var input: UsbEndpoint? = null
        var output: UsbEndpoint? = null
        for (index in 0 until usbInterface.endpointCount) {
            val endpoint = runCatching { usbInterface.getEndpoint(index) }.getOrNull() ?: continue
            if (endpoint.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (endpoint.direction == UsbConstants.USB_DIR_IN) {
                if (input == null) input = endpoint
            } else if (output == null) {
                output = endpoint
            }
        }
        return if (input != null && output != null) input to output else null
    }

    private fun interruptInEndpoint(usbInterface: UsbInterface): UsbEndpoint? {
        for (index in 0 until usbInterface.endpointCount) {
            val endpoint = runCatching { usbInterface.getEndpoint(index) }.getOrNull() ?: continue
            if (endpoint.type == UsbConstants.USB_ENDPOINT_XFER_INT &&
                endpoint.direction == UsbConstants.USB_DIR_IN
            ) {
                return endpoint
            }
        }
        return null
    }

    private fun endpointLabel(endpoint: UsbEndpoint): String = String.format(
        Locale.US,
        "0x%02X %s %s",
        endpoint.address and 0xFF,
        if (endpoint.direction == UsbConstants.USB_DIR_IN) "IN" else "OUT",
        when (endpoint.type) {
            UsbConstants.USB_ENDPOINT_XFER_BULK -> "BULK"
            UsbConstants.USB_ENDPOINT_XFER_INT -> "INTERRUPT"
            UsbConstants.USB_ENDPOINT_XFER_ISOC -> "ISOCHRONOUS"
            else -> "CONTROL"
        },
    )

    private fun ByteArray.toHex(): String = joinToString(" ") { String.format(Locale.US, "%02X", it) }
}

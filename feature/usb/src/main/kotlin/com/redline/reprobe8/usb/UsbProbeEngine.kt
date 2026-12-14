package com.redline.reprobe8.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import java.nio.ByteBuffer
import java.util.concurrent.TimeoutException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Permission-gated, user-initiated USB class probes. Every probe opens one
 * device, claims one interface, performs one bounded read-only operation, then
 * releases the interface and closes the connection.
 */
class UsbProbeEngine(private val context: Context) {

    sealed interface ProbeResult {
        data class Success(val title: String, val lines: List<String>) : ProbeResult
        data class Failure(val message: String) : ProbeResult
    }

    suspend fun monitorCdc(device: UsbDevice, timeoutMs: Int = 2_000): ProbeResult =
        withContext(Dispatchers.IO) {
            probe(device) { connection ->
                val dataInterface = findInterface(device, 0x0A)
                    ?: return@probe ProbeResult.Failure("No CDC data interface (class 0x0A) found.")
                val (input, _) = bulkEndpoints(dataInterface)
                    ?: return@probe ProbeResult.Failure("No bulk endpoints on the CDC data interface.")
                val communication = findInterface(device, 0x02)
                if (!claim(connection, dataInterface)) {
                    return@probe ProbeResult.Failure("Could not claim CDC data interface.")
                }
                try {
                    communication?.let {
                        try {
                            connection.controlTransfer(
                                0x21,
                                0x22,
                                0x0003,
                                it.id,
                                null,
                                0,
                                timeoutMs,
                            )
                        } catch (_: Exception) {
                            // DTR/RTS setup is best-effort; some CDC bridges do not need it.
                        }
                    }
                    val buffer = ByteArray(input.maxPacketSize.coerceAtLeast(64))
                    val read = connection.bulkTransfer(input, buffer, buffer.size, timeoutMs)
                    if (read <= 0) {
                        ProbeResult.Failure("No CDC data received within ${timeoutMs}ms.")
                    } else {
                        ProbeResult.Success(
                            title = "CDC / SERIAL MONITOR",
                            lines = listOf(
                                "Device: ${device.productName ?: device.deviceName}",
                                "Data interface: ${dataInterface.id}",
                                "Endpoint: ${endpointLabel(input)}",
                                "Received: $read bytes",
                                "Hex: ${buffer.copyOf(read).toHex()}",
                                "Read-only: no bulk OUT data was sent.",
                            ),
                        )
                    }
                } finally {
                    try {
                        connection.releaseInterface(dataInterface)
                    } catch (_: Exception) {
                        // The device may already be gone.
                    }
                }
            }
        }

    suspend fun monitorHid(device: UsbDevice, timeoutMs: Int = 2_000): ProbeResult =
        withContext(Dispatchers.IO) {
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
                    val inquiry = runCatching { MassStorageProtocol.parseInquiry(inquiryCsw.first) }.getOrNull()
                    val capacityTag = (System.nanoTime() and 0x7FFFFFFF).toInt()
                    val capacityCsw = runBotCommand(
                        connection,
                        input,
                        output,
                        MassStorageProtocol.buildReadCapacityCbw(capacityTag),
                        expectedTag = capacityTag,
                        dataLength = 8,
                        timeoutMs = timeoutMs,
                    ) ?: return@probe ProbeResult.Failure("READ CAPACITY transport failed.")
                    if (capacityCsw.second.status != 0) {
                        return@probe ProbeResult.Failure("READ CAPACITY failed with CSW status ${capacityCsw.second.status}.")
                    }
                    val capacity = runCatching { MassStorageProtocol.parseReadCapacity(capacityCsw.first) }.getOrNull()
                    if (inquiry == null || capacity == null) {
                        return@probe ProbeResult.Failure("Could not parse Mass Storage responses.")
                    }
                    ProbeResult.Success(
                        title = "MASS STORAGE READ-ONLY PROBE",
                        lines = listOf(
                            "Device: ${device.productName ?: device.deviceName}",
                            "Vendor: ${inquiry.vendor}",
                            "Product: ${inquiry.product}",
                            "Revision: ${inquiry.revision}",
                            "Last LBA: ${capacity.lastLba}",
                            "Block size: ${capacity.blockSize} bytes",
                            "Capacity: ${formatBytes(capacity.capacityBytes)}",
                            "Read-only: only INQUIRY and READ CAPACITY were sent; no media blocks were read or written.",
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
        endpointAddress: Int,
        directionIn: Boolean,
        payload: ByteArray,
        timeoutMs: Int = 2_000,
    ): ProbeResult = withContext(Dispatchers.IO) {
        probe(device) { connection ->
            val match = findEndpoint(device, endpointAddress)
                ?: return@probe ProbeResult.Failure(
                    "Endpoint 0x${endpointAddress.toString(16).uppercase()} was not found.",
                )
            val (usbInterface, endpoint) = match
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
            if (!claim(connection, usbInterface)) {
                return@probe ProbeResult.Failure("Could not claim interface ${usbInterface.id}.")
            }
            try {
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
        val data = readExactly(connection, input, dataLength, timeoutMs) ?: return null
        val cswBytes = readExactly(connection, input, 13, timeoutMs) ?: return null
        val csw = runCatching {
            MassStorageProtocol.parseCsw(cswBytes, expectedTag = expectedTag)
        }.getOrNull() ?: return null
        return data to csw
    }

    private fun claim(connection: UsbDeviceConnection, usbInterface: UsbInterface): Boolean =
        connection.claimInterface(usbInterface, false) ||
            connection.claimInterface(usbInterface, true)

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
        return try {
            if (!request.initialize(connection, endpoint)) return -1
            val byteBuffer = if (endpoint.direction == UsbConstants.USB_DIR_IN) {
                ByteBuffer.allocate(length)
            } else {
                ByteBuffer.wrap(buffer, offset, length)
            }
            if (!request.queue(byteBuffer)) return -1
            val completed = try {
                connection.requestWait(timeoutMs.toLong())
            } catch (_: TimeoutException) {
                return -1
            }
            if (completed !== request) return -1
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
            try {
                request.close()
            } catch (_: Exception) {
                // Request cleanup is best-effort.
            }
        }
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

    private fun findEndpoint(device: UsbDevice, address: Int): Pair<UsbInterface, UsbEndpoint>? {
        for (configurationIndex in 0 until device.configurationCount) {
            val configuration = runCatching { device.getConfiguration(configurationIndex) }.getOrNull() ?: continue
            for (interfaceIndex in 0 until configuration.interfaceCount) {
                val usbInterface = runCatching { configuration.getInterface(interfaceIndex) }.getOrNull() ?: continue
                for (endpointIndex in 0 until usbInterface.endpointCount) {
                    val endpoint = runCatching { usbInterface.getEndpoint(endpointIndex) }.getOrNull() ?: continue
                    if (endpoint.address == address) return usbInterface to endpoint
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

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f GiB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KiB", bytes / 1024.0)
        else -> "$bytes bytes"
    }
}

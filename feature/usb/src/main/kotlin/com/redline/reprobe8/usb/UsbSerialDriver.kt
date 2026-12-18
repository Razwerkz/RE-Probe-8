package com.redline.reprobe8.usb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

enum class TerminalEncoding { ASCII, HEX }

data class UsbSerialCommand(
    val bmRequestType: Int,
    val bRequest: Int,
    val wValue: Int,
    val wIndex: Int,
    val data: ByteArray? = null,
    val description: String,
)

object UsbSerialDriver {
    const val DEFAULT_BAUD_RATE = 115200
    val SUPPORTED_BAUDS: List<Int> = listOf(9600, 19200, 38400, 57600, 115200, 230400)

    fun isSupportedBaud(baudRate: Int): Boolean = baudRate in SUPPORTED_BAUDS

    fun supportsVendor(vendorId: Int): Boolean =
        (vendorId and 0xFFFF) in setOf(0x1A86, 0x10C4, 0x0403, 0x067B)

    fun initCommands(
        vendorId: Int,
        interfaceClass: Int,
        interfaceId: Int,
        baudRate: Int = DEFAULT_BAUD_RATE,
    ): List<UsbSerialCommand> {
        val baud = baudRate.coerceAtLeast(1)
        return when {
            interfaceClass and 0xFF == 0x0A -> cdcAcmCommands(interfaceId, baud)
            vendorId and 0xFFFF == 0x1A86 -> ch34xCommands(interfaceId, baud)
            vendorId and 0xFFFF == 0x10C4 -> cp210xCommands(interfaceId, baud)
            vendorId and 0xFFFF == 0x0403 -> ftdiCommands(interfaceId, baud)
            vendorId and 0xFFFF == 0x067B -> pl2303Commands(interfaceId, baud)
            else -> cdcAcmCommands(interfaceId, baud)
        }
    }

    fun cdcAcmCommands(interfaceId: Int, baudRate: Int = DEFAULT_BAUD_RATE): List<UsbSerialCommand> = listOf(
        UsbSerialCommand(
            bmRequestType = 0x21,
            bRequest = 0x20,
            wValue = 0x0000,
            wIndex = interfaceId,
            data = lineCoding(baudRate),
            description = "CDC-ACM SET_LINE_CODING ${baudRate} 8N1",
        ),
        UsbSerialCommand(
            bmRequestType = 0x21,
            bRequest = 0x22,
            wValue = 0x0003,
            wIndex = interfaceId,
            data = null,
            description = "CDC-ACM SET_CONTROL_LINE_STATE DTR/RTS",
        ),
    )

    fun ch34xCommands(interfaceId: Int, baudRate: Int = DEFAULT_BAUD_RATE): List<UsbSerialCommand> {
        val raw = (48_000_000L / (2L * baudRate.coerceAtLeast(1))).coerceIn(1L, 0xFFFFL).toInt()
        val prescaler = if (raw > 0xFF) 1 else 2
        val divisor = (raw / prescaler).coerceAtLeast(1)
        return listOf(
            UsbSerialCommand(0x40, 0xA1, 0x0000, interfaceId, null, "CH34x serial init"),
            UsbSerialCommand(0x40, 0x9A, prescaler, interfaceId, null, "CH34x baud prescaler"),
            UsbSerialCommand(0x40, 0x9A, divisor, interfaceId, null, "CH34x baud divisor"),
        )
    }

    fun cp210xCommands(interfaceId: Int, baudRate: Int = DEFAULT_BAUD_RATE): List<UsbSerialCommand> = listOf(
        UsbSerialCommand(0x41, 0x00, 0x0001, interfaceId, null, "CP210x IFC_ENABLE"),
        UsbSerialCommand(
            0x41,
            0x1E,
            0x0000,
            interfaceId,
            le32(baudRate),
            "CP210x SET_BAUDRATE $baudRate",
        ),
        UsbSerialCommand(0x41, 0x03, 0x0800, interfaceId, null, "CP210x SET_LINE_CTL 8N1"),
    )

    fun ftdiCommands(interfaceId: Int, baudRate: Int = DEFAULT_BAUD_RATE): List<UsbSerialCommand> {
        val divisor = (3_000_000L / baudRate.coerceAtLeast(1)).coerceIn(1L, 0xFFFFL).toInt()
        return listOf(
            UsbSerialCommand(0x40, 0x00, 0x0000, interfaceId, null, "FTDI RESET"),
            UsbSerialCommand(
                0x40,
                0x04,
                divisor and 0xFFFF,
                interfaceId or (((divisor ushr 16) and 0xFF) shl 8),
                null,
                "FTDI SET_BAUDRATE $baudRate",
            ),
            UsbSerialCommand(0x40, 0x03, 0x0008, interfaceId, null, "FTDI SET_DATA 8N1"),
        )
    }

    fun pl2303Commands(interfaceId: Int, baudRate: Int = DEFAULT_BAUD_RATE): List<UsbSerialCommand> = listOf(
        UsbSerialCommand(
            0x21,
            0x20,
            0x0000,
            interfaceId,
            lineCoding(baudRate),
            "PL2303 SET_LINE_CODING ${baudRate} 8N1",
        ),
        UsbSerialCommand(0x21, 0x22, 0x0003, interfaceId, null, "PL2303 SET_CONTROL_LINE_STATE DTR/RTS"),
    )

    fun formatTerminal(bytes: ByteArray, encoding: TerminalEncoding): String = when (encoding) {
        TerminalEncoding.ASCII -> bytes.joinToString("") { value ->
            val intValue = value.toInt() and 0xFF
            when (intValue) {
                in 0x20..0x7E -> intValue.toChar().toString()
                0x0A -> "\n"
                0x0D -> "\r"
                0x09 -> "\t"
                else -> "."
            }
        }

        TerminalEncoding.HEX -> bytes.joinToString(" ") {
            String.format(Locale.US, "%02X", it.toInt() and 0xFF)
        }
    }

    private fun lineCoding(baudRate: Int): ByteArray {
        val bytes = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
        bytes.putInt(baudRate)
        bytes.put(0x00)
        bytes.put(0x00)
        bytes.put(0x08)
        return bytes.array()
    }

    private fun le32(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
}

package com.redline.reprobe8.bluetooth

class BleScanThrottle(
    private val maxStarts: Int = 4,
    private val windowMs: Long = 30_000L,
) {
    private val starts = ArrayDeque<Long>()

    private fun prune(nowMs: Long) {
        while (starts.isNotEmpty() && nowMs - starts.first() >= windowMs) {
            starts.removeFirst()
        }
    }

    @Synchronized
    fun tryAcquire(nowMs: Long): Boolean {
        prune(nowMs)
        if (starts.size >= maxStarts) return false
        starts.addLast(nowMs)
        return true
    }

    @Synchronized
    fun rollback(nowMs: Long) {
        prune(nowMs)
        val index = starts.indexOfLast { it == nowMs }
        if (index >= 0) starts.removeAt(index)
    }

    @Synchronized
    fun retryAfterMs(nowMs: Long): Long {
        prune(nowMs)
        if (starts.size < maxStarts) return 0L
        val oldest = starts.first()
        return (windowMs - (nowMs - oldest)).coerceAtLeast(0L)
    }

    @Synchronized
    fun remainingStarts(nowMs: Long): Int {
        prune(nowMs)
        return (maxStarts - starts.size).coerceAtLeast(0)
    }
}

fun bluetoothScanLocationError(locationEnabled: Boolean): String? =
    if (locationEnabled) {
        null
    } else {
        "Location services are off; enable Location before scanning Bluetooth devices."
    }

/** Process-wide BLE scan rate limit: navigating away cannot reset the 4-per-30s window. */
object BleScanGuard {
    private var throttle = BleScanThrottle()

    @Synchronized
    fun tryAcquire(nowMs: Long): Boolean = throttle.tryAcquire(nowMs)

    @Synchronized
    fun rollback(nowMs: Long) = throttle.rollback(nowMs)

    @Synchronized
    fun retryAfterMs(nowMs: Long): Long = throttle.retryAfterMs(nowMs)

    @Synchronized
    fun remainingStarts(nowMs: Long): Int = throttle.remainingStarts(nowMs)

    @Synchronized
    internal fun resetForTest() {
        throttle = BleScanThrottle()
    }
}

object GattNames {
    private val services: Map<String, String> = mapOf(
        "1800" to "Generic Access",
        "1801" to "Generic Attribute",
        "180a" to "Device Information",
        "180d" to "Heart Rate",
        "180f" to "Battery Service",
        "1812" to "Human Interface Device",
        "181a" to "Environmental Sensing",
    )

    private val characteristics: Map<String, String> = mapOf(
        "2a00" to "Device Name",
        "2a01" to "Appearance",
        "2a19" to "Battery Level",
        "2a24" to "Model Number String",
        "2a29" to "Manufacturer Name String",
        "2a37" to "Heart Rate Measurement",
        "2a6e" to "Temperature",
    )

    private val shortUuidRegex =
        Regex("^0000([0-9a-f]{4})-0000-1000-8000-00805f9b34fb$", RegexOption.IGNORE_CASE)

    fun serviceName(uuid: String): String {
        val short = shortCode(uuid)
        if (short != null) {
            services[short]?.let { return it }
            return "Service 0x${short.uppercase()}"
        }
        return "Service ${uuid.lowercase()}"
    }

    fun characteristicName(uuid: String): String {
        val short = shortCode(uuid)
        if (short != null) {
            characteristics[short]?.let { return it }
            return "Characteristic 0x${short.uppercase()}"
        }
        return "Characteristic ${uuid.lowercase()}"
    }

    fun describeProperties(properties: Int): String {
        val labels = mutableListOf<String>()
        if (properties and 0x01 != 0) labels += "BROADCAST"
        if (properties and 0x02 != 0) labels += "READ"
        if (properties and 0x04 != 0) labels += "WRITE NO RESPONSE"
        if (properties and 0x08 != 0) labels += "WRITE"
        if (properties and 0x10 != 0) labels += "NOTIFY"
        if (properties and 0x20 != 0) labels += "INDICATE"
        if (properties and 0x40 != 0) labels += "SIGNED WRITE"
        if (properties and 0x80 != 0) labels += "EXTENDED PROPERTIES"
        return if (labels.isEmpty()) "NONE" else labels.joinToString(", ")
    }

    private fun shortCode(uuid: String): String? =
        shortUuidRegex.matchEntire(uuid.trim())?.groupValues?.getOrNull(1)?.lowercase()
}

object BleAdvertisementFormatter {
    fun hex(bytes: ByteArray, maxBytes: Int = 24): String {
        val limit = minOf(bytes.size, maxBytes.coerceAtLeast(0))
        val text = (0 until limit).joinToString("") {
            String.format(java.util.Locale.US, "%02X", bytes[it].toInt() and 0xFF)
        }
        return if (bytes.size > limit) "$text…" else text
    }
}

data class BleScanDevice(
    val name: String?,
    val address: String,
    val rssi: Int,
    val serviceUuids: List<String>,
    val txPower: Int? = null,
    val connectable: Boolean? = null,
    val manufacturerData: Map<Int, String> = emptyMap(),
    val serviceData: Map<String, String> = emptyMap(),
)

data class BleScanResult(
    val devices: List<BleScanDevice>,
    val elapsedMs: Long,
)
data class ClassicScanDevice(
    val name: String?,
    val address: String,
    val rssi: Int?,
    val deviceClass: Int?,
    val className: String,
)

data class ClassicScanResult(
    val devices: List<ClassicScanDevice>,
    val elapsedMs: Long,
)

sealed interface ClassicScanOutcome {
    data class Success(val result: ClassicScanResult) : ClassicScanOutcome
    data class Failure(val message: String) : ClassicScanOutcome
}

object ClassicBluetoothFormatter {
    fun deviceClassLabel(deviceClass: Int?): String {
        if (deviceClass == null) return "unknown"
        val major = (deviceClass ushr 8) and 0x1F
        val label = when (major) {
            0x01 -> "COMPUTER"
            0x02 -> "PHONE"
            0x03 -> "LAN_ACCESS"
            0x04 -> "AUDIO_VIDEO"
            0x05 -> "PERIPHERAL"
            0x06 -> "IMAGING"
            0x07 -> "WEARABLE"
            0x08 -> "TOY"
            0x09 -> "HEALTH"
            else -> "MAJOR_0x${major.toString(16).uppercase()}"
        }
        return "$label (0x${deviceClass.toString(16).uppercase()})"
    }
}



sealed interface BleScanOutcome {
    data class Success(val result: BleScanResult) : BleScanOutcome
    data class Failure(val message: String) : BleScanOutcome
    data class Throttled(val retryAfterMs: Long) : BleScanOutcome
}

sealed interface BleGattOutcome {
    data class Success(val title: String, val lines: List<String>) : BleGattOutcome
    data class Failure(val message: String) : BleGattOutcome
}

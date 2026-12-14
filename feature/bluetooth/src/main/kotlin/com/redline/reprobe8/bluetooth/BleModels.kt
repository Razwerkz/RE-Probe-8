package com.redline.reprobe8.bluetooth

const val PERMISSION_BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
const val PERMISSION_BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
const val PERMISSION_ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"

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

/** Process-wide BLE scan rate limit: navigating away cannot reset the 4-per-30s window. */
object BleScanGuard {
    private var throttle = BleScanThrottle()

    @Synchronized
    fun tryAcquire(nowMs: Long): Boolean = throttle.tryAcquire(nowMs)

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

data class BleScanDevice(
    val name: String?,
    val address: String,
    val rssi: Int,
    val serviceUuids: List<String>,
)

data class BleScanResult(
    val devices: List<BleScanDevice>,
    val elapsedMs: Long,
)

sealed interface BleScanOutcome {
    data class Success(val result: BleScanResult) : BleScanOutcome
    data class Failure(val message: String) : BleScanOutcome
    data class Throttled(val retryAfterMs: Long) : BleScanOutcome
}

sealed interface BleGattOutcome {
    data class Success(val title: String, val lines: List<String>) : BleGattOutcome
    data class Failure(val message: String) : BleGattOutcome
}

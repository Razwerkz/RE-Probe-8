package com.redline.reprobe8.camera

const val PERMISSION_ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"

data class WifiSignal(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequencyMhz: Int,
)

data class WifiArMarker(
    val signal: WifiSignal,
    val slotIndex: Int,
    val x: Float,
    val y: Float,
)

object WifiSignalAr {
    private val SLOTS = listOf(
        0.22f to 0.28f,
        0.78f to 0.28f,
        0.22f to 0.52f,
        0.78f to 0.52f,
        0.22f to 0.76f,
        0.78f to 0.76f,
    )

    fun channelForFrequency(frequencyMhz: Int): Int = when {
        frequencyMhz == 2484 -> 14
        frequencyMhz in 2412..2472 -> (frequencyMhz - 2407) / 5
        frequencyMhz in 5180..5885 -> (frequencyMhz - 5000) / 5
        frequencyMhz in 5955..7115 -> (frequencyMhz - 5950) / 5
        else -> 0
    }

    fun bandLabel(frequencyMhz: Int): String = when {
        frequencyMhz in 2400..2500 -> "2.4 GHz"
        frequencyMhz in 4900..5895 -> "5 GHz"
        frequencyMhz in 5925..7125 -> "6 GHz"
        frequencyMhz > 0 -> "$frequencyMhz MHz"
        else -> "unknown"
    }

    fun signalLevel(rssi: Int): Int = when {
        rssi >= -50 -> 4
        rssi >= -60 -> 3
        rssi >= -70 -> 2
        rssi >= -80 -> 1
        else -> 0
    }

    fun signalPercent(rssi: Int): Int = (((rssi + 100) * 100) / 70).coerceIn(0, 100)

    fun organize(results: List<WifiSignal>, maxMarkers: Int = 6): List<WifiSignal> {
        if (maxMarkers <= 0) return emptyList()
        val strongestByKey = LinkedHashMap<String, WifiSignal>()
        for (signal in results) {
            val key = if (signal.ssid.isBlank() || signal.ssid.equals("<hidden>", ignoreCase = true)) {
                "bssid:${signal.bssid}"
            } else {
                "ssid:${signal.ssid.lowercase()}"
            }
            val existing = strongestByKey[key]
            if (existing == null || signal.rssi > existing.rssi) {
                strongestByKey[key] = signal
            }
        }
        return strongestByKey.values
            .sortedWith(
                compareByDescending<WifiSignal> { it.rssi }
                    .thenBy { it.ssid }
                    .thenBy { it.bssid },
            )
            .take(maxMarkers)
    }

    fun layout(networks: List<WifiSignal>): List<WifiArMarker> =
        networks.take(SLOTS.size).mapIndexed { index, signal ->
            WifiArMarker(
                signal = signal,
                slotIndex = index,
                x = SLOTS[index].first,
                y = SLOTS[index].second,
            )
        }
}

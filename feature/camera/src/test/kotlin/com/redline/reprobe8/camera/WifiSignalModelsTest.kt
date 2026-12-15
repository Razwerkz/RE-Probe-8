package com.redline.reprobe8.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiSignalModelsTest {

    private fun signal(
        ssid: String,
        bssid: String,
        rssi: Int,
        frequencyMhz: Int = 2412,
    ) = WifiSignal(ssid = ssid, bssid = bssid, rssi = rssi, frequencyMhz = frequencyMhz)

    @Test
    fun `maps common Wi-Fi frequencies to channels and bands`() {
        assertEquals(1, WifiSignalAr.channelForFrequency(2412))
        assertEquals(6, WifiSignalAr.channelForFrequency(2437))
        assertEquals(11, WifiSignalAr.channelForFrequency(2462))
        assertEquals(14, WifiSignalAr.channelForFrequency(2484))
        assertEquals(36, WifiSignalAr.channelForFrequency(5180))
        assertEquals(149, WifiSignalAr.channelForFrequency(5745))
        assertEquals(1, WifiSignalAr.channelForFrequency(5955))
        assertEquals(37, WifiSignalAr.channelForFrequency(6135))
        assertEquals(0, WifiSignalAr.channelForFrequency(900))

        assertEquals("2.4 GHz", WifiSignalAr.bandLabel(2412))
        assertEquals("5 GHz", WifiSignalAr.bandLabel(5180))
        assertEquals("6 GHz", WifiSignalAr.bandLabel(5955))
        assertEquals("900 MHz", WifiSignalAr.bandLabel(900))
        assertEquals("unknown", WifiSignalAr.bandLabel(0))
    }

    @Test
    fun `signal level and percent follow RSSI thresholds and clamp`() {
        assertEquals(4, WifiSignalAr.signalLevel(-30))
        assertEquals(4, WifiSignalAr.signalLevel(-50))
        assertEquals(3, WifiSignalAr.signalLevel(-51))
        assertEquals(3, WifiSignalAr.signalLevel(-60))
        assertEquals(2, WifiSignalAr.signalLevel(-61))
        assertEquals(2, WifiSignalAr.signalLevel(-70))
        assertEquals(1, WifiSignalAr.signalLevel(-71))
        assertEquals(1, WifiSignalAr.signalLevel(-80))
        assertEquals(0, WifiSignalAr.signalLevel(-81))
        assertEquals(0, WifiSignalAr.signalLevel(-120))

        assertEquals(100, WifiSignalAr.signalPercent(-30))
        assertEquals(100, WifiSignalAr.signalPercent(-20))
        assertEquals(0, WifiSignalAr.signalPercent(-100))
        assertEquals(0, WifiSignalAr.signalPercent(-120))
        assertTrue(WifiSignalAr.signalPercent(-70) in 1..99)
    }

    @Test
    fun `organize deduplicates by SSID keeps strongest sorts by RSSI and caps count`() {
        val networks = listOf(
            signal("Office", "aa:00:00:00:00:01", -72),
            signal("Cafe", "bb:00:00:00:00:02", -48),
            signal("Office", "aa:00:00:00:00:03", -55),
            signal("<hidden>", "cc:00:00:00:00:04", -66),
            signal("<hidden>", "dd:00:00:00:00:05", -62),
            signal("Lab", "ee:00:00:00:00:06", -60),
        )

        val organized = WifiSignalAr.organize(networks, maxMarkers = 4)
        assertEquals(4, organized.size)
        assertEquals(listOf("Cafe", "Office", "Lab", "<hidden>"), organized.map { it.ssid })
        assertEquals("aa:00:00:00:00:03", organized[1].bssid)
        assertEquals(-55, organized[1].rssi)
        assertEquals("dd:00:00:00:00:05", organized[3].bssid)
        assertTrue(WifiSignalAr.organize(networks, maxMarkers = 0).isEmpty())
        assertTrue(WifiSignalAr.organize(emptyList()).isEmpty())
    }

    @Test
    fun `layout assigns markers to fixed edge slots within normalized bounds`() {
        val networks = listOf(
            signal("A", "01", -45),
            signal("B", "02", -55),
            signal("C", "03", -65),
        )
        val markers = WifiSignalAr.layout(networks)
        assertEquals(3, markers.size)
        assertEquals(listOf(0, 1, 2), markers.map { it.slotIndex })
        assertEquals(listOf("A", "B", "C"), markers.map { it.signal.ssid })
        markers.forEach { marker ->
            assertTrue(marker.x in 0f..1f)
            assertTrue(marker.y in 0f..1f)
        }
        assertTrue(markers[0].x < markers[1].x)
        assertTrue(markers[0].y < markers[2].y)
        assertEquals(6, WifiSignalAr.layout((1..10).map { signal("N$it", "%02d".format(it), -40 - it) }).size)
    }
}

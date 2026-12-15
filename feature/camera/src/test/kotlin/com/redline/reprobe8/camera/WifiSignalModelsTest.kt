package com.redline.reprobe8.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiSignalModelsTest {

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
    fun `formats latency and parses little-endian DHCP gateway addresses`() {
        assertEquals("12 ms", WifiSignalAr.formatLatency(12L))
        assertEquals("0 ms", WifiSignalAr.formatLatency(-3L))
        assertEquals("— ms", WifiSignalAr.formatLatency(null))

        assertEquals("192.168.1.1", WifiSignalAr.ipv4FromDhcpInt(0x0101A8C0))
        assertEquals("10.0.0.254", WifiSignalAr.ipv4FromDhcpInt(0xFE00000A.toInt()))
        assertNull(WifiSignalAr.ipv4FromDhcpInt(0))
    }

    @Test
    fun `connected wifi status converts to a frozen pin snapshot`() {
        val status = ConnectedWifiStatus(
            ssid = "Razwerkz Corporation",
            bssid = "28:74:f5:43:51:f8",
            rssi = -42,
            frequencyMhz = 5200,
            latencyMs = 14L,
        )
        val snapshot = status.toPinSnapshot()
        assertEquals(
            WifiPinSnapshot(
                ssid = "Razwerkz Corporation",
                bssid = "28:74:f5:43:51:f8",
                rssi = -42,
                frequencyMhz = 5200,
                latencyMs = 14L,
            ),
            snapshot,
        )
    }
}

package com.redline.reprobe8.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WifiSignalModelsTest {

    @Test
    fun `band labels identify common Wi-Fi bands`() {
        assertEquals("2.4 GHz", WifiSignalAr.bandLabel(2412))
        assertEquals("5 GHz", WifiSignalAr.bandLabel(5180))
        assertEquals("6 GHz", WifiSignalAr.bandLabel(5955))
        assertEquals("900 MHz", WifiSignalAr.bandLabel(900))
        assertEquals("unknown", WifiSignalAr.bandLabel(0))
    }

    @Test
    fun `signal level follows RSSI thresholds`() {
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
    fun `gateway latency probes require local network permission on API 37 only`() {
        assertEquals(
            "192.168.1.1",
            gatewayToProbe(sdkInt = 36, hasLocalNetworkPermission = false, gateway = "192.168.1.1"),
        )
        assertEquals(
            "192.168.1.1",
            gatewayToProbe(sdkInt = 37, hasLocalNetworkPermission = true, gateway = "192.168.1.1"),
        )
        assertNull(gatewayToProbe(sdkInt = 37, hasLocalNetworkPermission = false, gateway = "192.168.1.1"))
        assertNull(gatewayToProbe(sdkInt = 36, hasLocalNetworkPermission = true, gateway = null))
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

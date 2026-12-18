package com.redline.reprobe8.camera

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WifiArPinOverlayTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun pinCardsUseLodPillsAndExpandTheFocusedPinCard() {
        val firstSnapshot = WifiPinSnapshot(
            ssid = "LabNet",
            bssid = "aa:bb:cc:dd:ee:01",
            rssi = -42,
            frequencyMhz = 5180,
            latencyMs = 12L,
            txLinkSpeedMbps = 866,
            rxLinkSpeedMbps = 780,
            wifiStandard = "Wi-Fi 6",
            channelWidthMhz = 80,
            isRoamPoint = true,
            rttDistanceMm = 2_450,
        )
        val secondSnapshot = WifiPinSnapshot(
            ssid = "LabNet",
            bssid = "aa:bb:cc:dd:ee:02",
            rssi = -68,
            frequencyMhz = 5180,
            latencyMs = 48L,
            wifiStandard = "Wi-Fi 6",
            channelWidthMhz = 80,
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(modifier = Modifier.size(360.dp, 420.dp)) {
                    WifiArPinOverlay(
                        pins = listOf(
                            ArPinUi(
                                id = 1,
                                x = 140f,
                                y = 170f,
                                tracking = true,
                                snapshot = firstSnapshot,
                                worldX = 0f,
                                worldZ = 0f,
                            ),
                            ArPinUi(
                                id = 2,
                                x = 300f,
                                y = 340f,
                                tracking = true,
                                snapshot = secondSnapshot,
                                worldX = 3f,
                                worldZ = 0f,
                            ),
                        ),
                        currentReading = WifiPinSnapshot(
                            ssid = "LabNet",
                            bssid = "aa:bb:cc:dd:ee:01",
                            rssi = -41,
                            frequencyMhz = 5180,
                            latencyMs = 8L,
                        ),
                        statusText = "AUTO PIN EVERY 1 M · 2 PINS",
                        errorMessage = null,
                        camera = ArCameraUi(worldX = 1f, worldZ = 0f, headingRadians = 0f),
                        walkPath = listOf(ArWorldPoint(0f, 0f, 0f), ArWorldPoint(1f, 0f, 0f)),
                    )
                }
            }
        }

        compose.onNodeWithText("WI-FI AR · AUTO PIN EVERY 1 M · 2 PINS").assertIsDisplayed()
        compose.onNodeWithText("HERE · LabNet").assertIsDisplayed()
        compose.onNodeWithText("RSSI -41 dBm · LATENCY 8 ms").assertIsDisplayed()
        compose.onAllNodesWithText("LabNet").assertCountEquals(1)
        compose.onNodeWithText("SNAPSHOT · PIN 1").assertIsDisplayed()
        compose.onNodeWithText("RSSI -42 dBm").assertIsDisplayed()
        compose.onNodeWithText("LATENCY 12 ms").assertIsDisplayed()
        compose.onNodeWithText("Wi-Fi 6 · 80 MHz").assertIsDisplayed()
        compose.onNodeWithText("TX 866 / RX 780 Mbps").assertIsDisplayed()
        compose.onNodeWithText("RTT 2450 mm").assertIsDisplayed()
        compose.onNodeWithText("BSSID ROAM").assertIsDisplayed()
        compose.onNodeWithText("-68").assertIsDisplayed()
        compose.onNodeWithText("RSSI -68 dBm").assertDoesNotExist()
        compose.onNodeWithText("SNAPSHOT · PIN 2").assertDoesNotExist()

        compose.onNodeWithText("-68").performClick()
        compose.onNodeWithText("SNAPSHOT · PIN 2").assertIsDisplayed()
        compose.onNodeWithText("RSSI -68 dBm").assertIsDisplayed()
        compose.onNodeWithText("LATENCY 48 ms").assertIsDisplayed()
        compose.onNodeWithText("-42").assertIsDisplayed()
        compose.onNodeWithText("SNAPSHOT · PIN 1").assertDoesNotExist()
    }

    @Test
    fun pinCardShowsMissingSnapshotPlaceholderAndMinimapCollapses() {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(modifier = Modifier.size(360.dp, 420.dp)) {
                    WifiArPinOverlay(
                        pins = listOf(
                            ArPinUi(id = 1, x = 200f, y = 280f, tracking = true, snapshot = null),
                        ),
                        currentReading = null,
                        statusText = "AUTO PIN EVERY 1 M · 1 PIN",
                        errorMessage = null,
                    )
                }
            }
        }

        compose.onNodeWithText("NO WI-FI SNAPSHOT").assertIsDisplayed()
        compose.onNodeWithText("SNAPSHOT · PIN 1").assertIsDisplayed()
        compose.onNodeWithText("RSSI —").assertIsDisplayed()
        compose.onNodeWithText("LATENCY —").assertIsDisplayed()
        compose.onNodeWithText("HIDE MAP").assertIsDisplayed()
        compose.onNodeWithText("HIDE MAP").performClick()
        compose.onNodeWithText("MAP").assertIsDisplayed()
    }
}

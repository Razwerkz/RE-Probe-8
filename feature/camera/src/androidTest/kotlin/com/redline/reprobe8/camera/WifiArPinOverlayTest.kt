package com.redline.reprobe8.camera

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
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
    fun pinCardsShowPerLocationSnapshots() {
        val firstSnapshot = WifiPinSnapshot(
            ssid = "LabNet",
            bssid = "aa:bb:cc:dd:ee:01",
            rssi = -42,
            frequencyMhz = 5180,
            latencyMs = 12L,
        )
        val secondSnapshot = WifiPinSnapshot(
            ssid = "LabNet",
            bssid = "aa:bb:cc:dd:ee:01",
            rssi = -68,
            frequencyMhz = 5180,
            latencyMs = 48L,
        )
        compose.setContent {
            Box(modifier = Modifier.size(360.dp, 420.dp)) {
                WifiArPinOverlay(
                    pins = listOf(
                        ArPinUi(id = 1, x = 140f, y = 170f, tracking = true, snapshot = firstSnapshot),
                        ArPinUi(id = 2, x = 300f, y = 340f, tracking = true, snapshot = secondSnapshot),
                    ),
                    currentReading = WifiPinSnapshot(
                        ssid = "LabNet",
                        bssid = "aa:bb:cc:dd:ee:01",
                        rssi = -41,
                        frequencyMhz = 5180,
                        latencyMs = 8L,
                    ),
                    statusText = "AUTO PIN EVERY 10 S · 2 PINS",
                    errorMessage = null,
                )
            }
        }

        compose.onNodeWithText("WI-FI AR · AUTO PIN EVERY 10 S · 2 PINS").assertIsDisplayed()
        compose.onNodeWithText("HERE · LabNet").assertIsDisplayed()
        compose.onNodeWithText("RSSI -41 dBm · LATENCY 8 ms").assertIsDisplayed()
        compose.onAllNodesWithText("LabNet").assertCountEquals(2)
        compose.onNodeWithText("SNAPSHOT · PIN 1").assertIsDisplayed()
        compose.onNodeWithText("SNAPSHOT · PIN 2").assertIsDisplayed()
        compose.onNodeWithText("RSSI -42 dBm").assertIsDisplayed()
        compose.onNodeWithText("LATENCY 12 ms").assertIsDisplayed()
        compose.onNodeWithText("RSSI -68 dBm").assertIsDisplayed()
        compose.onNodeWithText("LATENCY 48 ms").assertIsDisplayed()
    }

    @Test
    fun pinCardShowsMissingSnapshotPlaceholder() {
        compose.setContent {
            Box(modifier = Modifier.size(360.dp, 420.dp)) {
                WifiArPinOverlay(
                    pins = listOf(ArPinUi(id = 1, x = 200f, y = 280f, tracking = true, snapshot = null)),
                    currentReading = null,
                    statusText = "AUTO PIN EVERY 10 S · 1 PIN",
                    errorMessage = null,
                )
            }
        }

        compose.onNodeWithText("NO WI-FI SNAPSHOT").assertIsDisplayed()
        compose.onNodeWithText("SNAPSHOT · PIN 1").assertIsDisplayed()
        compose.onNodeWithText("RSSI —").assertIsDisplayed()
        compose.onNodeWithText("LATENCY —").assertIsDisplayed()
    }
}

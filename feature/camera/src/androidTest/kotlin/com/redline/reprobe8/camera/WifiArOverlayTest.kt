package com.redline.reprobe8.camera

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WifiArOverlayTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun overlayShowsNetworkMarkersAndRssi() {
        val networks = listOf(
            WifiSignal(ssid = "LabNet", bssid = "aa:bb:cc:dd:ee:01", rssi = -48, frequencyMhz = 5180),
            WifiSignal(ssid = "Guest", bssid = "aa:bb:cc:dd:ee:02", rssi = -72, frequencyMhz = 2412),
        )
        compose.setContent {
            Box(modifier = Modifier.size(360.dp, 300.dp)) {
                WifiArOverlay(
                    networks = networks,
                    scanning = false,
                    error = null,
                    topInset = 0.dp,
                )
            }
        }

        compose.onNodeWithText("WI-FI AR · 2 NETWORKS").assertIsDisplayed()
        compose.onNodeWithText("LabNet").assertIsDisplayed()
        compose.onNodeWithText("-48 dBm").assertIsDisplayed()
        compose.onNodeWithText("Guest").assertIsDisplayed()
        compose.onNodeWithText("-72 dBm").assertIsDisplayed()
    }

    @Test
    fun overlayShowsScanningStateWhenEmpty() {
        compose.setContent {
            Box(modifier = Modifier.size(360.dp, 300.dp)) {
                WifiArOverlay(
                    networks = emptyList(),
                    scanning = true,
                    error = null,
                    topInset = 0.dp,
                )
            }
        }
        compose.onNodeWithText("WI-FI AR · SCANNING…").assertIsDisplayed()
    }

    @Test
    fun overlayShowsScanErrorWhenEmpty() {
        compose.setContent {
            Box(modifier = Modifier.size(360.dp, 300.dp)) {
                WifiArOverlay(
                    networks = emptyList(),
                    scanning = false,
                    error = "Wi-Fi scan requires location permission.",
                    topInset = 0.dp,
                )
            }
        }
        compose.onNodeWithText("Wi-Fi scan requires location permission.").assertIsDisplayed()
    }
}

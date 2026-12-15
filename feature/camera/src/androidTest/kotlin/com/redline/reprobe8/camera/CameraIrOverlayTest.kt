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
class CameraIrOverlayTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun overlayShowsDetectedIrHotspotLuminanceAndUvcHud() {
        val frame = IrFrameSnapshot(
            detection = IrDetection(
                average = 42.0,
                peak = 240.0,
                hotspots = listOf(
                    IrHotspot(
                        left = 0.4f,
                        top = 0.4f,
                        right = 0.6f,
                        bottom = 0.6f,
                        centerX = 0.5f,
                        centerY = 0.5f,
                        peak = 240.0,
                        contrast = 198.0,
                    ),
                ),
                heatmap = IrHeatmap(
                    columns = 2,
                    rows = 2,
                    values = floatArrayOf(0f, 1f, 0f, 0.5f),
                ),
            ),
            imageWidth = 640,
            imageHeight = 480,
            rotationDegrees = 90,
        )

        compose.setContent {
            Box(modifier = Modifier.size(320.dp, 240.dp)) {
                IrPreviewOverlay(
                    frame = frame,
                    mirrored = false,
                    externalInput = true,
                    externalAvailable = false,
                    topInset = 0.dp,
                )
            }
        }

        compose.onNodeWithText("IR HOTSPOTS: 1").assertIsDisplayed()
        compose.onNodeWithText("LUM 42.0 · PEAK 240.0").assertIsDisplayed()
        compose.onNodeWithText("UVC: NOT EXPOSED").assertIsDisplayed()
    }

    @Test
    fun overlayShowsNoneWhenNoHotspotIsDetected() {
        val frame = IrFrameSnapshot(
            detection = IrDetection(average = 20.0, peak = 90.0, hotspots = emptyList()),
            imageWidth = 640,
            imageHeight = 480,
            rotationDegrees = 0,
        )

        compose.setContent {
            Box(modifier = Modifier.size(320.dp, 240.dp)) {
                IrPreviewOverlay(
                    frame = frame,
                    mirrored = true,
                    externalInput = true,
                    externalAvailable = true,
                    topInset = 0.dp,
                )
            }
        }

        compose.onNodeWithText("IR HOTSPOTS: NONE").assertIsDisplayed()
        compose.onNodeWithText("UVC: AVAILABLE").assertIsDisplayed()
    }

    @Test
    fun builtInCameraShowsHardwareLimitationInsteadOfIrHotspots() {
        compose.setContent {
            Box(modifier = Modifier.size(320.dp, 240.dp)) {
                IrPreviewOverlay(
                    frame = null,
                    mirrored = false,
                    externalInput = false,
                    externalAvailable = false,
                    topInset = 0.dp,
                )
            }
        }

        compose.onNodeWithText("IR DETECTION UNAVAILABLE").assertIsDisplayed()
        compose.onNodeWithText("IR HOTSPOTS: NONE").assertDoesNotExist()
        compose.onNodeWithText("UVC: NOT EXPOSED").assertDoesNotExist()
    }
}

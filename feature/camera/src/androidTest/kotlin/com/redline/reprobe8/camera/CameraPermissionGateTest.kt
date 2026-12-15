package com.redline.reprobe8.camera

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CameraPermissionGateTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun cameraScreenWithoutPermissionShowsGateAndNoCameraControls() {
        compose.setContent { CameraScreen() }

        compose.onNodeWithText("CAMERA NEEDED").assertIsDisplayed()
        compose.onNodeWithText("GRANT CAMERA ACCESS").assertIsDisplayed()
        compose.onNodeWithText("PCB LOUPE").assertDoesNotExist()
        compose.onNodeWithText("OCR / BARCODE").assertDoesNotExist()
        compose.onNodeWithText("PWM / LED").assertDoesNotExist()
    }
}

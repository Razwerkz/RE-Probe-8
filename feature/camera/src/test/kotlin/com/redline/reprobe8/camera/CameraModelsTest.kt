package com.redline.reprobe8.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraModelsTest {

    @Test
    fun `modes cover required camera tools in order`() {
        assertEquals(
            listOf("VIEWFINDER", "OCR / BARCODE", "NV LOW LIGHT", "WIFI AR"),
            CameraMode.entries.map { it.label },
        )
    }

    @Test
    fun `camera ocr barcode report includes recognized text and barcodes`() {
        val report = buildCameraOcrReport("HELLO world", listOf("12345", "https://example.test"))

        assertTrue(report.contains("CAMERA OCR / BARCODE"))
        assertTrue(report.contains("HELLO world"))
        assertTrue(report.contains("12345"))
        assertTrue(report.contains("https://example.test"))

        val empty = buildCameraOcrReport("", emptyList())
        assertTrue(empty.contains("No text recognized"))
        assertTrue(empty.contains("None detected"))
    }

    @Test
    fun `image analysis is bound only for OCR barcode mode`() {
        CameraMode.entries.forEach { mode ->
            assertEquals(mode == CameraMode.OCR_BARCODE, CameraTuning.shouldBindImageAnalysis(mode))
        }
    }

    @Test
    fun `frame throttle enforces minimum interval`() {
        val gate = FrameThrottle(minIntervalMs = 100L)
        assertTrue(gate.shouldProcess(1_000L))
        assertFalse(gate.shouldProcess(1_050L))
        assertFalse(gate.shouldProcess(1_099L))
        assertTrue(gate.shouldProcess(1_100L))
    }

    @Test
    fun `torch is an independent control limited to viewfinder and low light modes`() {
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.LOW_LIGHT, torchRequested = false))
        assertTrue(CameraTuning.shouldEnableTorch(CameraMode.LOW_LIGHT, torchRequested = true))
        assertTrue(CameraTuning.shouldEnableTorch(CameraMode.VIEWFINDER, torchRequested = true))
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.VIEWFINDER, torchRequested = false))
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.OCR_BARCODE, torchRequested = true))
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.WIFI_AR, torchRequested = true))
    }

    @Test
    fun `torch requires an available flash unit and resets after bind or lens change`() {
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.LOW_LIGHT, true, hasFlashUnit = false))
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.VIEWFINDER, true, hasFlashUnit = false))
        assertTrue(CameraTuning.shouldEnableTorch(CameraMode.LOW_LIGHT, true, hasFlashUnit = true))
        assertTrue(CameraTuning.torchStateAfterBind(torchOn = true, hasFlashUnit = true))
        assertFalse(CameraTuning.torchStateAfterBind(torchOn = true, hasFlashUnit = false))
        assertFalse(CameraTuning.torchStateAfterBind(torchOn = false, hasFlashUnit = true))
    }

    @Test
    fun `torch strength clamps to supported levels and reports unsupported as zero`() {
        assertEquals(0, CameraTuning.clampTorchStrength(3, maxStrengthLevel = 0))
        assertEquals(1, CameraTuning.clampTorchStrength(0, maxStrengthLevel = 5))
        assertEquals(5, CameraTuning.clampTorchStrength(9, maxStrengthLevel = 5))
        assertEquals(3, CameraTuning.clampTorchStrength(3, maxStrengthLevel = 5))
        assertEquals(1, CameraTuning.clampTorchStrength(3, maxStrengthLevel = 1))
    }

    @Test
    fun `mode switch clears torch outside viewfinder and low light and always clears boost outside low light`() {
        assertEquals(
            CameraModeSwitchState(torchOn = true, lowLightBoost = false),
            CameraTuning.stateAfterModeSwitch(CameraMode.VIEWFINDER, torchOn = true, lowLightBoost = true),
        )
        assertEquals(
            CameraModeSwitchState(torchOn = true, lowLightBoost = true),
            CameraTuning.stateAfterModeSwitch(CameraMode.LOW_LIGHT, torchOn = true, lowLightBoost = true),
        )
        assertEquals(
            CameraModeSwitchState(torchOn = false, lowLightBoost = false),
            CameraTuning.stateAfterModeSwitch(CameraMode.OCR_BARCODE, torchOn = true, lowLightBoost = true),
        )
        assertEquals(
            CameraModeSwitchState(torchOn = false, lowLightBoost = false),
            CameraTuning.stateAfterModeSwitch(CameraMode.WIFI_AR, torchOn = true, lowLightBoost = true),
        )
    }

    @Test
    fun `exposure boost picks maximum positive compensation`() {
        assertNull(CameraTuning.exposureIndexForBoost(null, boost = true))
        assertNull(CameraTuning.exposureIndexForBoost(-2..4, boost = false))
        assertEquals(4, CameraTuning.exposureIndexForBoost(-2..4, boost = true))
        assertEquals(0, CameraTuning.exposureIndexForBoost(0..0, boost = true))
    }
}

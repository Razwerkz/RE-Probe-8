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
            listOf("PCB LOUPE", "OCR / BARCODE", "NV LOW LIGHT", "NIR / UVC", "PWM / LED"),
            CameraMode.entries.map { it.label },
        )
    }

    @Test
    fun `luminance analyzer respects row and pixel strides`() {
        val data = ByteArray(6 * 3)
        val rows = listOf(
            intArrayOf(10, 20, 30, 40),
            intArrayOf(50, 60, 70, 80),
            intArrayOf(90, 100, 110, 120),
        )
        rows.forEachIndexed { y, values ->
            values.forEachIndexed { x, value ->
                data[y * 6 + x] = value.toByte()
            }
        }
        val stats = LuminanceAnalyzer.analyzeYPlane(
            data = data,
            width = 4,
            height = 3,
            rowStride = 6,
            pixelStride = 1,
            sampleStep = 1,
        )
        assertEquals(65.0, stats.average, 0.001)
        assertEquals(120.0, stats.peak, 0.001)

        val strided = ByteArray(8)
        strided[0] = 10
        strided[2] = 30
        strided[4] = 50
        val stridedStats = LuminanceAnalyzer.analyzeYPlane(
            data = strided,
            width = 3,
            height = 1,
            rowStride = 8,
            pixelStride = 2,
            sampleStep = 1,
        )
        assertEquals(30.0, stridedStats.average, 0.001)
        assertEquals(50.0, stridedStats.peak, 0.001)
    }

    @Test
    fun `luminance analyzer handles empty or degenerate input`() {
        val stats = LuminanceAnalyzer.analyzeYPlane(ByteArray(0), 4, 4, 4)
        assertEquals(0.0, stats.average, 0.0)
        assertEquals(0.0, stats.peak, 0.0)
        val zeroWidth = LuminanceAnalyzer.analyzeYPlane(ByteArray(4), 0, 4, 4)
        assertEquals(LuminanceStats(0.0, 0.0), zeroWidth)
    }

    @Test
    fun `pwm trace keeps last samples normalized and clamped`() {
        val trace = PwmTrace(capacity = 3)
        trace.add(10.0)
        trace.add(20.0)
        trace.add(30.0)
        assertEquals(listOf(10.0, 20.0, 30.0), trace.samples())
        trace.add(40.0)
        assertEquals(listOf(20.0, 30.0, 40.0), trace.samples())
        val normalized = trace.normalizedPoints()
        assertEquals(3, normalized.size)
        assertEquals(20f / 255f, normalized[0], 0.001f)
        trace.add(300.0)
        assertEquals(1.0f, trace.normalizedPoints().last(), 0.0001f)
        trace.add(-5.0)
        assertEquals(0.0f, trace.normalizedPoints().last(), 0.0001f)
    }

    @Test
    fun `pwm trace clears its history`() {
        val trace = PwmTrace(capacity = 4)
        trace.add(10.0)
        trace.add(20.0)
        trace.clear()
        assertTrue(trace.samples().isEmpty())
        assertTrue(trace.normalizedPoints().isEmpty())
        trace.add(40.0)
        assertEquals(listOf(40.0), trace.samples())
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
    fun `luminance analyzer ignores bytes beyond dataSize`() {
        val buffer = ByteArray(16) { 200.toByte() }
        buffer[0] = 10
        buffer[1] = 30
        val stats = LuminanceAnalyzer.analyzeYPlane(
            data = buffer,
            width = 2,
            height = 1,
            rowStride = 2,
            pixelStride = 1,
            sampleStep = 1,
            dataSize = 2,
        )
        assertEquals(20.0, stats.average, 0.001)
        assertEquals(30.0, stats.peak, 0.001)
    }

    @Test
    fun `torch is an independent control limited to loupe and low light modes`() {
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.LOW_LIGHT, torchRequested = false))
        assertTrue(CameraTuning.shouldEnableTorch(CameraMode.LOW_LIGHT, torchRequested = true))
        assertTrue(CameraTuning.shouldEnableTorch(CameraMode.PCB_LOUPE, torchRequested = true))
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.PCB_LOUPE, torchRequested = false))
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.OCR_BARCODE, torchRequested = true))
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.NIR_UVC, torchRequested = true))
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.PWM_VIEWER, torchRequested = true))
    }

    @Test
    fun `torch requires an available flash unit and resets after bind or lens change`() {
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.LOW_LIGHT, true, hasFlashUnit = false))
        assertFalse(CameraTuning.shouldEnableTorch(CameraMode.PCB_LOUPE, true, hasFlashUnit = false))
        assertTrue(CameraTuning.shouldEnableTorch(CameraMode.LOW_LIGHT, true, hasFlashUnit = true))
        assertTrue(CameraTuning.torchStateAfterBind(torchOn = true, hasFlashUnit = true))
        assertFalse(CameraTuning.torchStateAfterBind(torchOn = true, hasFlashUnit = false))
        assertFalse(CameraTuning.torchStateAfterBind(torchOn = false, hasFlashUnit = true))
    }

    @Test
    fun `mode switch clears torch outside loupe and low light and always clears boost outside low light`() {
        assertEquals(
            CameraModeSwitchState(torchOn = true, lowLightBoost = false),
            CameraTuning.stateAfterModeSwitch(CameraMode.PCB_LOUPE, torchOn = true, lowLightBoost = true),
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
            CameraTuning.stateAfterModeSwitch(CameraMode.NIR_UVC, torchOn = true, lowLightBoost = true),
        )
        assertEquals(
            CameraModeSwitchState(torchOn = false, lowLightBoost = false),
            CameraTuning.stateAfterModeSwitch(CameraMode.PWM_VIEWER, torchOn = true, lowLightBoost = true),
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

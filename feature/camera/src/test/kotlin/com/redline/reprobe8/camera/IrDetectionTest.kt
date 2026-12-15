package com.redline.reprobe8.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IrDetectionTest {

    @Test
    fun `detects bright localized hotspot with normalized bounds centroid and contrast`() {
        val width = 20
        val height = 20
        val data = ByteArray(width * height) { 10 }
        for (y in 4 until 8) {
            for (x in 8 until 12) {
                data[y * width + x] = 240.toByte()
            }
        }

        val detection = IrDetector.detectYPlane(
            data = data,
            width = width,
            height = height,
            rowStride = width,
            sampleStep = 1,
        )

        assertEquals(240.0, detection.peak, 0.001)
        assertEquals(19.2, detection.average, 0.001)
        val hotspot = detection.hotspots.single()
        assertEquals(0.4f, hotspot.left, 0.001f)
        assertEquals(0.2f, hotspot.top, 0.001f)
        assertEquals(0.6f, hotspot.right, 0.001f)
        assertEquals(0.4f, hotspot.bottom, 0.001f)
        assertEquals(0.5f, hotspot.centerX, 0.001f)
        assertEquals(0.3f, hotspot.centerY, 0.001f)
        assertEquals(240.0, hotspot.peak, 0.001)
        assertEquals(240.0 - detection.average, hotspot.contrast, 0.001)
    }

    @Test
    fun `detector respects row stride pixel stride and dataSize`() {
        val width = 6
        val height = 2
        val rowStride = 20
        val pixelStride = 2
        val data = ByteArray(rowStride * height) { 5 }
        for (y in 0 until height) {
            for (x in 2 until 4) {
                data[y * rowStride + x * pixelStride] = 230.toByte()
            }
        }

        val detection = IrDetector.detectYPlane(
            data = data,
            width = width,
            height = height,
            rowStride = rowStride,
            pixelStride = pixelStride,
            dataSize = data.size,
            sampleStep = 1,
        )

        val hotspot = detection.hotspots.single()
        assertEquals(2f / 6f, hotspot.left, 0.001f)
        assertEquals(4f / 6f, hotspot.right, 0.001f)
        assertEquals(0f, hotspot.top, 0.001f)
        assertEquals(1f, hotspot.bottom, 0.001f)
        assertEquals(230.0, hotspot.peak, 0.001)

        val clipped = IrDetector.detectYPlane(
            data = data,
            width = width,
            height = height,
            rowStride = rowStride,
            pixelStride = pixelStride,
            dataSize = rowStride,
            sampleStep = 1,
        )
        assertEquals(1, clipped.hotspots.size)
        assertEquals(0.5f, clipped.hotspots.single().bottom, 0.001f)

        val excluded = IrDetector.detectYPlane(
            data = data,
            width = width,
            height = height,
            rowStride = rowStride,
            pixelStride = pixelStride,
            dataSize = 2,
            sampleStep = 1,
        )
        assertTrue(excluded.hotspots.isEmpty())
    }

    @Test
    fun `no hotspot for dark frames or full-frame ambient brightness`() {
        val dark = IrDetector.detectYPlane(ByteArray(64) { 20 }, 8, 8, 8, sampleStep = 1)
        assertTrue(dark.hotspots.isEmpty())
        assertEquals(20.0, dark.average, 0.001)

        val uniformBright = IrDetector.detectYPlane(ByteArray(64) { 255.toByte() }, 8, 8, 8, sampleStep = 1)
        assertTrue(uniformBright.hotspots.isEmpty())
    }

    @Test
    fun `heatmap emphasizes luminance above frame average and stays empty for uniform frames`() {
        val width = 20
        val height = 20
        val data = ByteArray(width * height) { 10 }
        for (y in 4 until 8) {
            for (x in 8 until 12) data[y * width + x] = 255.toByte()
        }
        val detection = IrDetector.detectYPlane(data, width, height, width, sampleStep = 1)
        assertEquals(20, detection.heatmap.columns)
        assertEquals(20, detection.heatmap.rows)
        assertEquals(1f, detection.heatmap.intensity(8, 4), 0.001f)
        assertEquals(0f, detection.heatmap.intensity(0, 0), 0.001f)

        val uniform = IrDetector.detectYPlane(ByteArray(64) { 100 }, 8, 8, 8, sampleStep = 1)
        assertEquals(0f, uniform.heatmap.intensity(0, 0), 0.001f)
        assertEquals(0, IrDetector.detectYPlane(ByteArray(0), 4, 4, 4).heatmap.columns)
    }

    @Test
    fun `handles empty invalid and zero max hotspots inputs`() {
        assertEquals(IrDetection(0.0, 0.0, emptyList()), IrDetector.detectYPlane(ByteArray(0), 4, 4, 4))
        assertEquals(IrDetection(0.0, 0.0, emptyList()), IrDetector.detectYPlane(ByteArray(8), 0, 4, 4))
        assertEquals(IrDetection(0.0, 0.0, emptyList()), IrDetector.detectYPlane(ByteArray(8), 4, 4, 0))

        val data = ByteArray(16) { 10 }
        data[5] = 230.toByte()
        val none = IrDetector.detectYPlane(data, 4, 4, 4, sampleStep = 1, maxHotspots = 0)
        assertTrue(none.hotspots.isEmpty())
    }

    @Test
    fun `detects multiple hotspots sorted by peak and capped`() {
        val width = 30
        val height = 10
        val data = ByteArray(width * height) { 10 }
        for (y in 2 until 5) {
            for (x in 2 until 5) data[y * width + x] = 200.toByte()
        }
        for (y in 2 until 6) {
            for (x in 20 until 24) data[y * width + x] = 255.toByte()
        }

        val detection = IrDetector.detectYPlane(data, width, height, width, sampleStep = 1)
        assertEquals(2, detection.hotspots.size)
        assertEquals(255.0, detection.hotspots[0].peak, 0.001)
        assertEquals(200.0, detection.hotspots[1].peak, 0.001)
        assertTrue(detection.hotspots[0].centerX > detection.hotspots[1].centerX)

        val capped = IrDetector.detectYPlane(data, width, height, width, sampleStep = 1, maxHotspots = 1)
        assertEquals(1, capped.hotspots.size)
        assertEquals(255.0, capped.hotspots.single().peak, 0.001)
    }
}

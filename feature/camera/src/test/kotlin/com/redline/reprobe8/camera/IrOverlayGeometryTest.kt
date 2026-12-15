package com.redline.reprobe8.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class IrOverlayGeometryTest {

    private fun hotspot(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ) = IrHotspot(
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        centerX = (left + right) / 2f,
        centerY = (top + bottom) / 2f,
        peak = 240.0,
        contrast = 200.0,
    )

    @Test
    fun `maps normalized hotspot to same-aspect view`() {
        val mapped = mapIrHotspotToView(
            hotspot = hotspot(0.25f, 0.2f, 0.75f, 0.8f),
            imageWidth = 100,
            imageHeight = 100,
            rotationDegrees = 0,
            mirrored = false,
            viewWidth = 200f,
            viewHeight = 200f,
        )
        assertEquals(50f, mapped.left, 0.001f)
        assertEquals(40f, mapped.top, 0.001f)
        assertEquals(150f, mapped.right, 0.001f)
        assertEquals(160f, mapped.bottom, 0.001f)
    }

    @Test
    fun `rotates clockwise 90 degrees and swaps dimensions`() {
        val mapped = mapIrHotspotToView(
            hotspot = hotspot(0.2f, 0.1f, 0.4f, 0.3f),
            imageWidth = 200,
            imageHeight = 100,
            rotationDegrees = 90,
            mirrored = false,
            viewWidth = 100f,
            viewHeight = 200f,
        )
        assertEquals(70f, mapped.left, 0.001f)
        assertEquals(40f, mapped.top, 0.001f)
        assertEquals(90f, mapped.right, 0.001f)
        assertEquals(80f, mapped.bottom, 0.001f)
    }

    @Test
    fun `mirrors horizontally for front camera preview`() {
        val mapped = mapIrHotspotToView(
            hotspot = hotspot(0.2f, 0.2f, 0.4f, 0.6f),
            imageWidth = 100,
            imageHeight = 100,
            rotationDegrees = 0,
            mirrored = true,
            viewWidth = 100f,
            viewHeight = 100f,
        )
        assertEquals(60f, mapped.left, 0.001f)
        assertEquals(20f, mapped.top, 0.001f)
        assertEquals(80f, mapped.right, 0.001f)
        assertEquals(60f, mapped.bottom, 0.001f)
    }

    @Test
    fun `fill center crops edges for wider image in square view`() {
        val mapped = mapIrHotspotToView(
            hotspot = hotspot(0.25f, 0.25f, 0.5f, 0.75f),
            imageWidth = 200,
            imageHeight = 100,
            rotationDegrees = 0,
            mirrored = false,
            viewWidth = 100f,
            viewHeight = 100f,
        )
        assertEquals(0f, mapped.left, 0.001f)
        assertEquals(25f, mapped.top, 0.001f)
        assertEquals(50f, mapped.right, 0.001f)
        assertEquals(75f, mapped.bottom, 0.001f)
    }

    @Test
    fun `invalid dimensions return zero rect`() {
        val mapped = mapIrHotspotToView(
            hotspot = hotspot(0.2f, 0.2f, 0.4f, 0.4f),
            imageWidth = 0,
            imageHeight = 100,
            rotationDegrees = 0,
            mirrored = false,
            viewWidth = 100f,
            viewHeight = 100f,
        )
        assertEquals(IrOverlayRect(0f, 0f, 0f, 0f), mapped)
    }
}

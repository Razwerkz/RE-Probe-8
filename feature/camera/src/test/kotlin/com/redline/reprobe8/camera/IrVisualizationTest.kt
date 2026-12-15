package com.redline.reprobe8.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IrVisualizationTest {

    @Test
    fun `palette is transparent for background and bright for peak signal`() {
        assertEquals(0, IrPalette.argb(0f))
        assertEquals(0, IrPalette.argb(-1f))
        val peak = IrPalette.argb(1f)
        assertEquals(255, (peak ushr 24) and 0xFF)
        assertTrue(((peak ushr 16) and 0xFF) > 220)
        assertTrue(((peak ushr 8) and 0xFF) > 220)
        assertTrue((peak and 0xFF) > 220)
        val mid = IrPalette.argb(0.5f)
        assertTrue(((mid ushr 24) and 0xFF) > 0)
        assertNotEquals(mid, peak)
        assertNotEquals(mid, 0)
    }

    @Test
    fun `rasterizer preserves orientation for zero rotation and mirroring`() {
        val heatmap = IrHeatmap(
            columns = 2,
            rows = 2,
            values = floatArrayOf(
                0f, 1f,
                0f, 0.5f,
            ),
        )
        val plain = IrRasterizer.render(heatmap, rotationDegrees = 0, mirrored = false)
        assertEquals(2, plain.width)
        assertEquals(2, plain.height)
        assertEquals(IrPalette.argb(0f), plain.argb[0])
        assertEquals(IrPalette.argb(1f), plain.argb[1])
        assertEquals(IrPalette.argb(0.5f), plain.argb[3])

        val mirrored = IrRasterizer.render(heatmap, rotationDegrees = 0, mirrored = true)
        assertEquals(IrPalette.argb(1f), mirrored.argb[0])
        assertEquals(IrPalette.argb(0f), mirrored.argb[1])
        assertEquals(IrPalette.argb(0.5f), mirrored.argb[2])
        assertEquals(IrPalette.argb(0f), mirrored.argb[3])
    }

    @Test
    fun `rasterizer rotates 90 degrees clockwise and swaps dimensions`() {
        val heatmap = IrHeatmap(
            columns = 2,
            rows = 3,
            values = floatArrayOf(
                0f, 0.25f,
                0.5f, 0.75f,
                1f, 0f,
            ),
        )
        val raster = IrRasterizer.render(heatmap, rotationDegrees = 90, mirrored = false)
        assertEquals(3, raster.width)
        assertEquals(2, raster.height)
        // Source (col=1, row=0) -> display (x=rows-1-row=2, y=col=1).
        assertEquals(IrPalette.argb(0.25f), raster.argb[1 * 3 + 2])
        // Source (col=0, row=2) -> display (x=0, y=0).
        assertEquals(IrPalette.argb(1f), raster.argb[0])
        // Source (col=1, row=1) -> display (x=1, y=1).
        assertEquals(IrPalette.argb(0.75f), raster.argb[1 * 3 + 1])
    }

    @Test
    fun `rasterizer rotates 180 and 270 degrees`() {
        val heatmap = IrHeatmap(
            columns = 2,
            rows = 2,
            values = floatArrayOf(
                0f, 0.25f,
                0.5f, 1f,
            ),
        )
        val r180 = IrRasterizer.render(heatmap, rotationDegrees = 180, mirrored = false)
        assertEquals(IrPalette.argb(1f), r180.argb[0])
        assertEquals(IrPalette.argb(0f), r180.argb[3])

        val r270 = IrRasterizer.render(heatmap, rotationDegrees = 270, mirrored = false)
        assertEquals(2, r270.width)
        assertEquals(2, r270.height)
        // Source (col=0,row=0) -> display x=row=0, y=cols-1-col=1.
        assertEquals(IrPalette.argb(0f), r270.argb[1 * 2 + 0])
        // Source (col=1,row=1) -> display x=1, y=0.
        assertEquals(IrPalette.argb(1f), r270.argb[1])
    }

    @Test
    fun `rasterizer handles empty heatmap`() {
        val raster = IrRasterizer.render(IrHeatmap.EMPTY, rotationDegrees = 0, mirrored = false)
        assertEquals(0, raster.width)
        assertEquals(0, raster.height)
        assertTrue(raster.argb.isEmpty())
    }

    @Test
    fun `destination rect fills view and crops centered`() {
        val crop = irImageDestinationRect(
            imageWidth = 200,
            imageHeight = 100,
            rotationDegrees = 0,
            viewWidth = 100f,
            viewHeight = 100f,
        )
        assertEquals(-50f, crop.left, 0.001f)
        assertEquals(0f, crop.top, 0.001f)
        assertEquals(150f, crop.right, 0.001f)
        assertEquals(100f, crop.bottom, 0.001f)

        val rotated = irImageDestinationRect(
            imageWidth = 200,
            imageHeight = 100,
            rotationDegrees = 90,
            viewWidth = 100f,
            viewHeight = 200f,
        )
        assertEquals(0f, rotated.left, 0.001f)
        assertEquals(0f, rotated.top, 0.001f)
        assertEquals(100f, rotated.right, 0.001f)
        assertEquals(200f, rotated.bottom, 0.001f)

        assertEquals(
            IrOverlayRect(0f, 0f, 0f, 0f),
            irImageDestinationRect(0, 100, 0, 100f, 100f),
        )
    }
}

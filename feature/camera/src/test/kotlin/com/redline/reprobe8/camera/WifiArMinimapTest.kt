package com.redline.reprobe8.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiArMinimapTest {

    @Test
    fun `viewport centers bounds and keeps all points inside padded radar`() {
        val viewport = computeMinimapViewport(
            pins = listOf(ArWorldPoint(0f, 0f, 0f), ArWorldPoint(2f, 0f, 0f)),
            walkPath = listOf(ArWorldPoint(0f, 0f, 0f), ArWorldPoint(1f, 0f, 0f)),
            camera = ArWorldPoint(2f, 0f, 0f),
            minRangeMeters = 2f,
        )
        assertEquals(1f, viewport.centerX, 0.0001f)
        assertEquals(0f, viewport.centerZ, 0.0001f)
        assertEquals(2f, viewport.rangeMeters, 0.0001f)

        val center = viewport.project(worldX = 1f, worldZ = 0f, canvasSizePx = 140f, paddingPx = 8f)
        assertEquals(70f, center.x, 0.0001f)
        assertEquals(70f, center.y, 0.0001f)

        val edge = viewport.project(worldX = 3f, worldZ = 0f, canvasSizePx = 140f, paddingPx = 8f)
        assertEquals(132f, edge.x, 0.0001f)
        assertEquals(70f, edge.y, 0.0001f)
    }

    @Test
    fun `viewport expands range for distant points`() {
        val viewport = computeMinimapViewport(
            pins = listOf(ArWorldPoint(0f, 0f, 0f), ArWorldPoint(10f, 0f, 0f)),
            walkPath = emptyList(),
            camera = null,
            minRangeMeters = 2f,
        )
        assertEquals(5f, viewport.centerX, 0.0001f)
        assertTrue(viewport.rangeMeters >= 6.25f)
        val projected = viewport.project(worldX = 10f, worldZ = 0f, canvasSizePx = 140f, paddingPx = 8f)
        assertTrue(projected.x <= 140f - 8f + 0.001f)
        assertTrue(projected.x >= 8f - 0.001f)
    }

    @Test
    fun `empty survey uses default origin viewport`() {
        val viewport = computeMinimapViewport(
            pins = emptyList(),
            walkPath = emptyList(),
            camera = null,
        )
        assertEquals(0f, viewport.centerX, 0.0001f)
        assertEquals(0f, viewport.centerZ, 0.0001f)
        assertEquals(2f, viewport.rangeMeters, 0.0001f)
    }
}

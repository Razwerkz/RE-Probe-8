package com.redline.reprobe8.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArProjectionTest {

    private fun identity(): FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    @Test
    fun `projects world point through identity matrix to NDC`() {
        val point = projectWorldPoint(floatArrayOf(0.25f, -0.5f, 0.2f), identity())!!
        assertEquals(0.25f, point.xNdc, 0.0001f)
        assertEquals(-0.5f, point.yNdc, 0.0001f)
        assertEquals(0.2f, point.zNdc, 0.0001f)
        assertEquals(1f, point.clipW, 0.0001f)
    }

    @Test
    fun `rejects points behind the camera`() {
        val behind = identity().apply {
            this[15] = -1f
        }
        assertNull(projectWorldPoint(floatArrayOf(0f, 0f, 1f), behind))
        assertNull(projectWorldPoint(floatArrayOf(1f, 0f), identity()))
    }

    @Test
    fun `places a point forward along the camera view axis`() {
        val forward = cameraRayPoint(identity(), 2f)!!
        assertEquals(0f, forward[0], 0.0001f)
        assertEquals(0f, forward[1], 0.0001f)
        assertEquals(-2f, forward[2], 0.0001f)

        val translated = identity().apply { this[12] = 3f }
        val offset = cameraRayPoint(translated, 1.5f)!!
        assertEquals(3f, offset[0], 0.0001f)
        assertEquals(0f, offset[1], 0.0001f)
        assertEquals(-1.5f, offset[2], 0.0001f)

        assertNull(cameraRayPoint(FloatArray(4), 2f))
    }

    @Test
    fun `multiplies translation and scale matrices in column-major order`() {
        val translate = identity().apply { this[12] = 3f }
        val scale = identity().apply {
            this[0] = 2f
            this[5] = 2f
            this[10] = 2f
        }
        val combined = multiplyMatrices4x4(translate, scale)
        assertEquals(2f, combined[0], 0.0001f)
        assertEquals(2f, combined[5], 0.0001f)
        assertEquals(3f, combined[12], 0.0001f)
    }
}

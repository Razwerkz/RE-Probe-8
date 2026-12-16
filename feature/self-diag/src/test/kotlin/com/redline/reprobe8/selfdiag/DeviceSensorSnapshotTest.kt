package com.redline.reprobe8.selfdiag

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceSensorSnapshotTest {
    @Test
    fun `sensor formatter renders fixed precision values`() {
        assertEquals("1.25, -2.00, 3.50", SensorSnapshotFormatter.format(floatArrayOf(1.25f, -2.0f, 3.5f)))
    }
}

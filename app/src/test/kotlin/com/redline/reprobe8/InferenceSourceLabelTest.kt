package com.redline.reprobe8

import com.redline.reprobe8.plugin.ProbeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InferenceSourceLabelTest {

    @Test
    fun `each workbench mode maps to a readable source label`() {
        assertEquals("USB probe", inferenceSourceLabel(ProbeMode.USB))
        assertEquals("Network probe", inferenceSourceLabel(ProbeMode.NETWORK))
        assertEquals("Bluetooth probe", inferenceSourceLabel(ProbeMode.BLUETOOTH))
        assertEquals("Camera OCR/barcode", inferenceSourceLabel(ProbeMode.CAMERA))
        assertEquals("Self-Diagnosis", inferenceSourceLabel(ProbeMode.SELF_DIAG))
        assertEquals("Hacking report", inferenceSourceLabel(ProbeMode.HACKING))
        assertEquals("Reverse-Engineering", inferenceSourceLabel(ProbeMode.RE))
        assertNull(inferenceSourceLabel(ProbeMode.INFERENCE))
    }
}

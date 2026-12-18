package com.redline.reprobe8.plugin

import com.redline.reprobe8.diagnostics.CaptureLockerStore
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CaptureRelayTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `controller saves reloads deletes and opens captures in RE`() {
        try {
            val store = CaptureLockerStore(File(tempFolder.root, "locker"))
            val controller = CaptureLockerController(store)
            CaptureRelay.install(controller)

            val text = CaptureRelay.saveText(
                mode = "NETWORK",
                title = "DNS report",
                text = "DNS OK",
                tags = listOf("dns"),
            )
            assertNotNull(text)
            assertEquals(listOf(text), controller.records.value)
            assertEquals(listOf(text), CaptureRelay.controller()!!.refresh())

            val binary = CaptureRelay.saveBinary(
                mode = "USB",
                title = "Raw descriptors",
                bytes = byteArrayOf(0x12, 0x01, 0x00, 0x02),
            )
            assertNotNull(binary)
            assertArrayEquals(
                byteArrayOf(0x12, 0x01, 0x00, 0x02),
                controller.payloadBytes(binary!!),
            )

            assertTrue(CaptureRelay.openInRe(binary))
            val pending = ReInputRelay.pending.value
            assertNotNull(pending)
            assertEquals("Raw descriptors", pending!!.name)
            assertEquals("USB", pending.sourceLabel)
            assertArrayEquals(byteArrayOf(0x12, 0x01, 0x00, 0x02), pending.bytes)
            ReInputRelay.consume()
            assertNull(ReInputRelay.pending.value)

            assertTrue(controller.delete(binary.id))
            assertEquals(listOf(text), controller.records.value)
            CaptureRelay.install(null)
            assertTrue(CaptureRelay.saveText("RE", "No relay", "x").let { it == null })
        } finally {
            ReInputRelay.consume()
            CaptureRelay.install(null)
        }
    }

    @Test
    fun `capture prompt includes text or bounded hex for binary payloads`() {
        val textRecord = com.redline.reprobe8.diagnostics.CaptureRecord(
            id = "1",
            mode = "NETWORK",
            title = "Probe",
            createdAtEpochMs = 5L,
            mimeType = "application/json",
            textPayload = "{\"ok\":true}",
            tags = listOf("tls"),
        )
        val textPrompt = captureInferencePrompt(textRecord, null)
        assertTrue(textPrompt.contains("CAPTURE: Probe (NETWORK)"))
        assertTrue(textPrompt.contains("{\"ok\":true}"))
        assertTrue(textPrompt.contains("tls"))

        val binaryRecord = textRecord.copy(
            id = "2",
            mode = "USB",
            title = "Descriptors",
            mimeType = "application/octet-stream",
            textPayload = null,
            binaryFileName = "2.bin",
            tags = emptyList(),
        )
        val binaryPrompt = captureInferencePrompt(binaryRecord, byteArrayOf(0x12, 0x01, 0xAB.toByte()))
        assertTrue(binaryPrompt.contains("BINARY 3 BYTES"))
        assertTrue(binaryPrompt.contains("12 01 AB"))
    }
}

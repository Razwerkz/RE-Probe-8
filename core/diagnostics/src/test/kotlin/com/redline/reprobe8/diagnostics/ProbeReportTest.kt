package com.redline.reprobe8.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeReportTest {

    @Test
    fun `toCompactPromptJson emits compact json with core fields`() {
        val report = ProbeReport(
            mode = "SELF_DIAG",
            generatedAtEpochMs = 1_700_000_000_000L,
            summary = "Foldable handset healthy",
            metrics = mapOf("battery.voltage_mv" to "4321", "thermal.status" to "2"),
            permissions = mapOf("CAMERA" to "DENIED"),
            findings = listOf("Thermal status NOMINAL"),
            notes = listOf("Snapshot from Self-Diag"),
        )

        val json = report.toCompactPromptJson()

        assertFalse("compact json must not contain newlines", json.contains('\n'))
        assertFalse("compact json must not contain pretty spaces", json.contains(": "))
        val obj = Json.parseToJsonElement(json).jsonObject
        assertEquals("SELF_DIAG", obj.getValue("mode").jsonPrimitive.content)
        assertEquals("Foldable handset healthy", obj.getValue("summary").jsonPrimitive.content)
        assertEquals("4321", obj.getValue("metrics").jsonObject.getValue("battery.voltage_mv").jsonPrimitive.content)
        assertEquals("DENIED", obj.getValue("permissions").jsonObject.getValue("CAMERA").jsonPrimitive.content)
    }

    @Test
    fun `toCompactPromptJson omits default empty sections to stay compact`() {
        val report = ProbeReport(mode = "USB", summary = "No device attached")

        val json = report.toCompactPromptJson()
        val obj = Json.parseToJsonElement(json).jsonObject

        assertEquals("USB", obj.getValue("mode").jsonPrimitive.content)
        assertFalse(obj.containsKey("metrics"))
        assertFalse(obj.containsKey("permissions"))
        assertFalse(obj.containsKey("findings"))
        assertFalse(obj.containsKey("notes"))
        assertFalse(obj.containsKey("generatedAtEpochMs"))
        assertTrue(json.length < 120)
    }
}

package com.redline.reprobe8.agent.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolRegistryTest {

    @Test
    fun `registry lists and finds tool specs`() {
        val usb = ProbeToolSpec(
            id = "usb.descriptors",
            title = "USB descriptors",
            description = "Read-only USB descriptor tree",
            risk = ToolRisk.READ_ONLY,
            availability = ToolAvailability.AVAILABLE,
            requiredPermissions = emptyList(),
            inputHint = "none",
        )
        val scan = ProbeToolSpec(
            id = "net.scan",
            title = "Network scan",
            description = "Approved TCP probe",
            risk = ToolRisk.ACTIVE,
            availability = ToolAvailability.PLANNED,
            requiredPermissions = listOf("android.permission.ACCESS_LOCAL_NETWORK"),
            inputHint = "host",
        )
        val registry = ToolRegistry(listOf(usb, scan))

        assertEquals(listOf(usb, scan), registry.all())
        assertEquals(scan, registry.find("net.scan"))
        assertNull(registry.find("missing"))
    }
}

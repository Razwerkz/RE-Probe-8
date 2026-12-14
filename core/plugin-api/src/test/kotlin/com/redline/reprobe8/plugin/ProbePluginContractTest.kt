package com.redline.reprobe8.plugin

import androidx.compose.runtime.Composable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbePluginContractTest {

    @Test
    fun `probe modes are declared in exact roadmap order with labels`() {
        assertEquals(
            listOf("USB", "Network", "Bluetooth", "Camera", "Self-Diagnosis", "Hacking", "Reverse-Engineering", "Inference"),
            ProbeMode.entries.map { it.label },
        )
        assertEquals(
            listOf("USB", "NETWORK", "BLUETOOTH", "CAMERA", "SELF_DIAG", "HACKING", "RE", "INFERENCE"),
            ProbeMode.entries.map { it.name },
        )
    }

    @Test
    fun `plugin status and safety mode expose expected values`() {
        assertEquals(listOf("ACTIVE", "STUB"), PluginStatus.entries.map { it.name })
        assertEquals(
            listOf("PASSIVE_ONLY", "ARMED_APPROVAL_REQUIRED"),
            SafetyMode.entries.map { it.name },
        )
    }

    @Test
    fun `probe plugin contract exposes metadata and permissions`() {
        val plugin = object : ProbePlugin {
            override val mode = ProbeMode.SELF_DIAG
            override val status = PluginStatus.ACTIVE
            override val summary = "Hardware readiness"
            override val requiredPermissions = listOf("android.permission.CAMERA")
            @Composable
            override fun Content(onSendToInference: (String) -> Unit) = Unit
        }

        assertEquals(ProbeMode.SELF_DIAG, plugin.mode)
        assertEquals(PluginStatus.ACTIVE, plugin.status)
        assertTrue(plugin.requiredPermissions.contains("android.permission.CAMERA"))
    }
}

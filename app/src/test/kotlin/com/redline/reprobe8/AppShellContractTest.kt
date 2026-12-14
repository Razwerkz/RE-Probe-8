package com.redline.reprobe8

import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.SafetyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppShellContractTest {

    @Test
    fun `default plugins cover all eight modes in roadmap order`() {
        val plugins = defaultPlugins()

        assertEquals(8, plugins.size)
        assertEquals(ProbeMode.entries.toList(), plugins.map { it.mode })
    }

    @Test
    fun `inference and self-diag are active and remaining six are stubs with planned scope`() {
        val plugins = defaultPlugins()

        val active = plugins.filter { it.status == PluginStatus.ACTIVE }.map { it.mode }
        assertEquals(listOf(ProbeMode.SELF_DIAG, ProbeMode.INFERENCE), active)

        val stubs = plugins.filter { it.status == PluginStatus.STUB }
        assertEquals(
            listOf(
                ProbeMode.USB,
                ProbeMode.NETWORK,
                ProbeMode.BLUETOOTH,
                ProbeMode.CAMERA,
                ProbeMode.HACKING,
                ProbeMode.RE,
            ),
            stubs.map { it.mode },
        )
        stubs.forEach { stub ->
            assertTrue("${stub.mode.label} must display its planned scope", stub.summary.isNotBlank())
        }

        val inference = plugins.first { it.mode == ProbeMode.INFERENCE }
        assertTrue(inference.requiredPermissions.contains("android.permission.USE_LOOPBACK_INTERFACE"))
        assertTrue(inference.summary.isNotBlank())
    }

    @Test
    fun `llm status banner uses the exact offline message`() {
        assertEquals("Online", llmStatusBanner(ServerStatus.ONLINE))
        assertEquals("Server is off — enable the Local LLM tile", llmStatusBanner(ServerStatus.OFFLINE))
    }

    @Test
    fun `safety mode badge labels passive only`() {
        assertEquals("PASSIVE ONLY", safetyModeLabel(SafetyMode.PASSIVE_ONLY))
        assertEquals("ARMED · APPROVAL REQUIRED", safetyModeLabel(SafetyMode.ARMED_APPROVAL_REQUIRED))
    }

    @Test
    fun `base url normalization trims whitespace and trailing slash and falls back to default`() {
        assertEquals("http://127.0.0.1:8080/v1", normalizeLlmBaseUrl("  http://127.0.0.1:8080/v1/  "))
        assertEquals(DEFAULT_LLM_BASE_URL, normalizeLlmBaseUrl("   "))
        assertEquals("http://127.0.0.1:9090/v1", normalizeLlmBaseUrl("http://127.0.0.1:9090/v1"))
    }

    @Test
    fun `base url validation accepts http and https urls with a host`() {
        assertTrue(isValidLlmBaseUrl("http://127.0.0.1:8080/v1"))
        assertTrue(isValidLlmBaseUrl("https://localhost:8443/v1"))
        assertFalse(isValidLlmBaseUrl(""))
        assertFalse(isValidLlmBaseUrl("ftp://127.0.0.1/v1"))
        assertFalse(isValidLlmBaseUrl("not a url"))
        assertFalse(isValidLlmBaseUrl("http://"))
    }
}

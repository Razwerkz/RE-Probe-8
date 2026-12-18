package com.redline.reprobe8

import com.redline.reprobe8.bluetooth.BluetoothPlugin
import com.redline.reprobe8.camera.CameraPlugin
import com.redline.reprobe8.hacking.HackingPlugin
import com.redline.reprobe8.inference.InferencePlugin
import com.redline.reprobe8.llm.ChatRequest
import com.redline.reprobe8.network.NetworkPlugin
import com.redline.reprobe8.llm.ChatStreamEvent
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmModel
import com.redline.reprobe8.llm.GEMINI_NANO_MODEL_ID
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LOCAL_LLM_PROVIDER_INFO
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.isGeminiNano
import com.redline.reprobe8.llm.LlmProviderKind
import com.redline.reprobe8.llm.LlmProviderMode
import com.redline.reprobe8.llm.ProviderSelection
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbePlugin
import com.redline.reprobe8.plugin.SafetyMode
import com.redline.reprobe8.re.RePlugin
import com.redline.reprobe8.selfdiag.SelfDiagPlugin
import com.redline.reprobe8.usb.UsbPlugin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppShellContractTest {

    private fun plugins(): List<ProbePlugin> = defaultPlugins(
        inferencePlugin = InferencePlugin(NoopLlmClient),
        selfDiagPlugin = SelfDiagPlugin(),
        usbPlugin = UsbPlugin(),
        hackingPlugin = HackingPlugin(NoopLlmClient),
        networkPlugin = NetworkPlugin(),
        bluetoothPlugin = BluetoothPlugin(),
        cameraPlugin = CameraPlugin(),
        rePlugin = RePlugin(),
    )

    @Test
    fun `default plugins cover all eight modes in roadmap order`() {
        val plugins = plugins()

        assertEquals(8, plugins.size)
        assertEquals(ProbeMode.entries.toList(), plugins.map { it.mode })
    }

    @Test
    fun `all eight modes are active`() {
        val plugins = plugins()

        val active = plugins.filter { it.status == PluginStatus.ACTIVE }.map { it.mode }
        assertEquals(ProbeMode.entries.toList(), active)

        val re = plugins.first { it.mode == ProbeMode.RE }
        assertEquals(PluginStatus.ACTIVE, re.status)
        assertTrue(re.requiredPermissions.contains(DeclaredPermissions.INTERNET))
        assertTrue(re.requiredPermissions.contains(DeclaredPermissions.USE_LOOPBACK_INTERFACE))
        assertTrue(re.summary.startsWith("Reverse-engineering workbench"))

        val usb = plugins.first { it.mode == ProbeMode.USB }
        assertEquals(PluginStatus.ACTIVE, usb.status)
        assertTrue(usb.summary.contains("Host Descriptor Engine"))
        assertTrue(usb.requiredPermissions.isEmpty())

        val network = plugins.first { it.mode == ProbeMode.NETWORK }
        assertEquals(PluginStatus.ACTIVE, network.status)
        assertTrue(network.requiredPermissions.contains(DeclaredPermissions.ACCESS_LOCAL_NETWORK))
        assertTrue(network.summary.isNotBlank())

        val bluetooth = plugins.first { it.mode == ProbeMode.BLUETOOTH }
        assertEquals(PluginStatus.ACTIVE, bluetooth.status)
        assertTrue(bluetooth.requiredPermissions.contains(DeclaredPermissions.BLUETOOTH_SCAN))
        assertTrue(bluetooth.summary.isNotBlank())

        val camera = plugins.first { it.mode == ProbeMode.CAMERA }
        assertEquals(PluginStatus.ACTIVE, camera.status)
        assertEquals(
            listOf(DeclaredPermissions.CAMERA, DeclaredPermissions.ACCESS_LOCAL_NETWORK),
            camera.requiredPermissions,
        )
        assertTrue(camera.summary.isNotBlank())

        val hacking = plugins.first { it.mode == ProbeMode.HACKING }
        assertEquals(PluginStatus.ACTIVE, hacking.status)
        assertTrue(hacking.summary.contains("Decepticon") || hacking.summary.contains("Local Agent Kit"))
        assertEquals(
            listOf(
                DeclaredPermissions.INTERNET,
                DeclaredPermissions.USE_LOOPBACK_INTERFACE,
                DeclaredPermissions.ACCESS_LOCAL_NETWORK,
                DeclaredPermissions.ACCESS_NETWORK_STATE,
                DeclaredPermissions.ACCESS_WIFI_STATE,
                DeclaredPermissions.BLUETOOTH_SCAN,
                DeclaredPermissions.BLUETOOTH_CONNECT,
                DeclaredPermissions.ACCESS_FINE_LOCATION,
            ),
            hacking.requiredPermissions,
        )

        val inference = plugins.first { it.mode == ProbeMode.INFERENCE }
        assertTrue(inference.requiredPermissions.contains(DeclaredPermissions.USE_LOOPBACK_INTERFACE))
        assertTrue(inference.summary.isNotBlank())

        val selfDiag = plugins.first { it.mode == ProbeMode.SELF_DIAG }
        assertTrue(selfDiag.requiredPermissions.isEmpty())
        assertTrue(selfDiag.summary.isNotBlank())
    }

    @Test
    fun `llm status banner uses the exact offline message`() {
        assertEquals("Online", llmStatusBanner(ServerStatus.ONLINE))
        assertEquals("Unable to reach inference server.", llmStatusBanner(ServerStatus.OFFLINE))
    }

    @Test
    fun `safety mode badge labels passive and armed states`() {
        assertEquals("PASSIVE ONLY", safetyModeLabel(SafetyMode.PASSIVE_ONLY))
        assertEquals("ARMED · APPROVAL REQUIRED", safetyModeLabel(SafetyMode.ARMED_APPROVAL_REQUIRED))
        assertEquals(SafetyMode.ARMED_APPROVAL_REQUIRED, safetyModeFor(plugins()))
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
        assertTrue(isValidLlmBaseUrl("http://localhost:8080/v1"))
        assertTrue(isValidLlmBaseUrl("http://[::1]:8080/v1"))
        assertTrue(isValidLlmBaseUrl("https://localhost:8443/v1"))
        assertTrue(isValidLlmBaseUrl("https://example.com/v1"))
        assertFalse(isValidLlmBaseUrl(""))
        assertFalse(isValidLlmBaseUrl("ftp://127.0.0.1/v1"))
        assertFalse(isValidLlmBaseUrl("not a url"))
        assertFalse(isValidLlmBaseUrl("http://"))
    }

    @Test
    fun `base url validation rejects cleartext http for non loopback hosts`() {
        assertFalse(isValidLlmBaseUrl("http://192.168.1.5:8080/v1"))
        assertFalse(isValidLlmBaseUrl("http://example.com:8080/v1"))
        assertFalse(isValidLlmBaseUrl("http://127.0.0.1.nip.io:8080/v1"))
    }

    @Test
    fun `base url validation error explains cleartext restriction`() {
        assertNull(llmBaseUrlValidationError("http://127.0.0.1:8080/v1"))
        assertNull(llmBaseUrlValidationError("http://localhost:8080/v1"))
        assertNull(llmBaseUrlValidationError("https://example.com/v1"))

        val cleartextError = llmBaseUrlValidationError("http://192.168.1.5:8080/v1")
        assertNotNull(cleartextError)
        assertTrue(cleartextError!!.contains("127.0.0.1"))
        assertTrue(cleartextError.contains("https://"))

        assertNotNull(llmBaseUrlValidationError("not a url"))
    }

    private object NoopLlmClient : LlmClientApi {
        override fun healthFlow(pollIntervalMs: Long): Flow<ServerStatus> = emptyFlow()
        override suspend fun checkHealth(): ServerStatus = ServerStatus.OFFLINE
        override suspend fun fetchModels(): List<LlmModel> = emptyList()
        override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = emptyFlow()
        override fun close() = Unit
    }

    @Test
    fun `gemini nano provider helper and banner prefix are provider aware`() {
        val nano = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 32768,
            toolCallingSupported = true,
        )
        assertTrue(nano.isGeminiNano)
        assertFalse(LOCAL_LLM_PROVIDER_INFO.isGeminiNano)
        assertEquals("GEMINI NANO //", llmProviderPrefix(nano))
        assertEquals("LOCAL LLM //", llmProviderPrefix(LOCAL_LLM_PROVIDER_INFO))
    }

    @Test
    fun `provider aware offline banner distinguishes Nano states`() {
        val nano = LlmProviderInfo(
            id = "gemini-nano",
            label = "Gemini Nano (AICore)",
            activeModelId = GEMINI_NANO_MODEL_ID,
            contextLimitTokens = 32768,
            toolCallingSupported = true,
        )
        assertEquals("Online", llmStatusBanner(ServerStatus.ONLINE, nano))

        val downloadable = llmStatusBanner(
            ServerStatus.OFFLINE,
            nano.copy(availability = LlmProviderAvailability.DOWNLOADABLE),
        )
        assertTrue(downloadable.contains("Gemini Nano"))
        assertTrue(downloadable.contains("downloadable"))
        assertTrue(downloadable.contains("Settings"))

        val downloading = llmStatusBanner(
            ServerStatus.OFFLINE,
            nano.copy(availability = LlmProviderAvailability.DOWNLOADING),
        )
        assertTrue(downloading.contains("downloading"))
        assertTrue(downloading.contains("Settings"))

        val unavailable = llmStatusBanner(
            ServerStatus.OFFLINE,
            nano.copy(availability = LlmProviderAvailability.UNAVAILABLE),
        )
        assertTrue(unavailable.contains("unavailable"))
        assertTrue(unavailable.contains("Settings"))

        assertEquals(
            "Unable to reach inference server.",
            llmStatusBanner(ServerStatus.OFFLINE, com.redline.reprobe8.llm.LOCAL_LLM_PROVIDER_INFO),
        )
    }

    @Test
    fun `provider selection labels describe auto and explicit choices`() {
        assertEquals(
            "Auto → Gemini Nano (AICore)",
            providerSelectionLabel(
                LlmProviderMode.AUTO,
                ProviderSelection(LlmProviderKind.GEMINI_NANO, LlmProviderKind.GEMINI_NANO),
            ),
        )
        assertEquals(
            "Auto → Local server (llama.cpp) (Gemini Nano unavailable)",
            providerSelectionLabel(
                LlmProviderMode.AUTO,
                ProviderSelection(LlmProviderKind.LOCAL_SERVER, LlmProviderKind.LOCAL_SERVER),
            ),
        )
        assertEquals(
            "Gemini Nano (AICore)",
            providerSelectionLabel(
                LlmProviderMode.GEMINI_NANO,
                ProviderSelection(LlmProviderKind.GEMINI_NANO, LlmProviderKind.GEMINI_NANO),
            ),
        )
        assertEquals(
            "Local server (llama.cpp)",
            providerSelectionLabel(
                LlmProviderMode.LOCAL_SERVER,
                ProviderSelection(LlmProviderKind.LOCAL_SERVER, LlmProviderKind.LOCAL_SERVER),
            ),
        )
    }
}

package com.redline.reprobe8

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.redline.reprobe8.bluetooth.BluetoothPlugin
import com.redline.reprobe8.camera.CameraPlugin
import com.redline.reprobe8.data.SettingsRepository
import com.redline.reprobe8.data.TetherController
import com.redline.reprobe8.hacking.HackingPlugin
import com.redline.reprobe8.inference.InferencePlugin
import com.redline.reprobe8.inference.InferencePromptRelay
import com.redline.reprobe8.llm.AutoFallbackLlmClient
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.llm.LlmClient
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmProviderKind
import com.redline.reprobe8.llm.LlmProviderMode
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.llm.selectProviders
import com.redline.reprobe8.nano.MlKitNanoBackend
import com.redline.reprobe8.nano.NanoLlmClient
import com.redline.reprobe8.nano.NanoModelManager
import com.redline.reprobe8.network.NetworkPlugin
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.SafetyMode
import com.redline.reprobe8.re.RePlugin
import com.redline.reprobe8.selfdiag.HostTelemetryCollector
import com.redline.reprobe8.selfdiag.SelfDiagPlugin
import com.redline.reprobe8.selfdiag.buildSelfDiagReport
import com.redline.reprobe8.tether.TetherServer
import com.redline.reprobe8.ui.HomeGridScreen
import com.redline.reprobe8.ui.ModeDetailScreen
import com.redline.reprobe8.ui.SettingsSheet
import com.redline.reprobe8.ui.theme.ReProbeTheme
import com.redline.reprobe8.usb.UsbPlugin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            ReProbeTheme {
                val windowSizeClass = calculateWindowSizeClass(this@MainActivity)
                val isUnfolded = windowSizeClass.widthSizeClass != WindowWidthSizeClass.Compact
                ReProbeApp(isUnfolded = isUnfolded)
            }
        }
    }
}

@Composable
fun ReProbeApp(isUnfolded: Boolean) {
    val context = LocalContext.current.applicationContext
    val settingsRepository = remember { SettingsRepository(context) }
    val llmBaseUrl by settingsRepository.llmBaseUrl.collectAsStateWithLifecycle(
        initialValue = DEFAULT_LLM_BASE_URL,
    )
    val providerMode by settingsRepository.llmProviderMode.collectAsStateWithLifecycle(
        initialValue = LlmProviderMode.AUTO,
    )

    val localLlmClient = remember(llmBaseUrl) { LlmClient(llmBaseUrl) }
    DisposableEffect(localLlmClient) {
        onDispose { localLlmClient.close() }
    }

    val nanoBackend = remember { MlKitNanoBackend() }
    val nanoManager = remember(nanoBackend) { NanoModelManager(nanoBackend) }
    val nanoClient = remember(nanoBackend, nanoManager) { NanoLlmClient(nanoBackend, nanoManager) }
    val nanoState by nanoManager.state.collectAsStateWithLifecycle(
        initialValue = nanoManager.state.value,
    )
    DisposableEffect(nanoManager) {
        onDispose { nanoManager.close() }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(nanoManager, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                nanoManager.refresh()
                delay(5_000L)
            }
        }
    }

    val selection = selectProviders(
        mode = providerMode,
        nanoAvailable = nanoState.isAvailable,
        nanoToolCallingSupported = nanoState.toolCallingSupported,
    )
    val autoClient = remember(localLlmClient, nanoClient) {
        AutoFallbackLlmClient(primary = nanoClient, fallback = localLlmClient)
    }
    val inferenceClient: LlmClientApi = when (selection.inference) {
        LlmProviderKind.GEMINI_NANO ->
            if (providerMode == LlmProviderMode.AUTO) autoClient else nanoClient

        LlmProviderKind.LOCAL_SERVER -> localLlmClient
    }
    val hackingClient: LlmClientApi = when (selection.hacking) {
        LlmProviderKind.GEMINI_NANO ->
            if (providerMode == LlmProviderMode.AUTO) autoClient else nanoClient

        LlmProviderKind.LOCAL_SERVER -> localLlmClient
    }
    val healthFlow = remember(inferenceClient) { inferenceClient.healthFlow() }
    val serverStatus by healthFlow.collectAsStateWithLifecycle(
        initialValue = ServerStatus.OFFLINE,
    )

    val plugins = remember(inferenceClient, hackingClient) {
        defaultPlugins(
            inferencePlugin = InferencePlugin(inferenceClient),
            selfDiagPlugin = SelfDiagPlugin(),
            usbPlugin = UsbPlugin(),
            hackingPlugin = HackingPlugin(hackingClient),
            networkPlugin = NetworkPlugin(),
            bluetoothPlugin = BluetoothPlugin(),
            cameraPlugin = CameraPlugin(),
            rePlugin = RePlugin(),
        )
    }
    val pluginsByMode = remember(plugins) { plugins.associateBy { it.mode } }
    var selectedModeName by rememberSaveable { mutableStateOf<String?>(null) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val tetherServer = remember(context) {
        TetherServer(
            port = 8090,
            snapshotProvider = {
                runCatching {
                    buildSelfDiagReport(HostTelemetryCollector(context).collect()).toCompactPromptJson()
                }.getOrElse { """{"error":"snapshot unavailable"}""" }
            },
        )
    }
    val tetherController = remember(tetherServer) { TetherController(tetherServer) }
    var tetherState by remember { mutableStateOf(TetherController.State(running = false, error = null)) }
    DisposableEffect(tetherServer) {
        onDispose { tetherServer.stop() }
    }

    val selectedPlugin = selectedModeName?.let { pluginsByMode[ProbeMode.valueOf(it)] }
    val sendToInference: (String) -> Unit = { prompt ->
        InferencePromptRelay.submit(prompt)
        selectedModeName = ProbeMode.INFERENCE.name
    }

    when (val plugin = selectedPlugin) {
        null -> HomeGridScreen(
            plugins = plugins,
            serverStatus = serverStatus,
            safetyMode = SafetyMode.PASSIVE_ONLY,
            llmBaseUrl = llmBaseUrl,
            llmProviderInfo = inferenceClient.providerInfo,
            isUnfolded = isUnfolded,
            onOpenSettings = {
                tetherState = tetherController.refresh()
                showSettings = true
            },
            onPluginClick = { mode -> selectedModeName = mode.name },
        )

        else -> ModeDetailScreen(
            plugin = plugin,
            isUnfolded = isUnfolded,
            onBack = { selectedModeName = null },
            onSendToInference = sendToInference,
        )
    }

    if (showSettings) {
        SettingsSheet(
            currentBaseUrl = llmBaseUrl,
            providerMode = providerMode,
            effectiveProviderLabel = providerSelectionLabel(providerMode, selection),
            nanoState = nanoState,
            onSelectProviderMode = { mode ->
                scope.launch {
                    settingsRepository.setLlmProviderMode(mode)
                    nanoManager.refresh()
                }
            },
            onDownloadNano = {
                scope.launch { nanoManager.download() }
            },
            onRefreshNano = {
                scope.launch { nanoManager.refresh(clearDownloadError = true) }
            },
            tetherRunning = tetherState.running,
            tetherError = tetherState.error,
            onDismiss = { showSettings = false },
            onSave = { url ->
                scope.launch { settingsRepository.setLlmBaseUrl(url) }
                showSettings = false
            },
            onToggleTethering = {
                tetherState = tetherController.toggle()
            },
        )
    }
}

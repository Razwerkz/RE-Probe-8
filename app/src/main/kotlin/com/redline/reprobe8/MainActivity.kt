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
import androidx.compose.runtime.SideEffect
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
import androidx.lifecycle.viewmodel.compose.viewModel
import com.redline.reprobe8.bluetooth.BluetoothPlugin
import com.redline.reprobe8.camera.CameraPlugin
import com.redline.reprobe8.data.SettingsRepository
import com.redline.reprobe8.data.TetherController
import com.redline.reprobe8.data.toggleTetherOnIo
import com.redline.reprobe8.diagnostics.CaptureLockerStore
import com.redline.reprobe8.hacking.HackingPlugin
import com.redline.reprobe8.inference.InferencePlugin
import com.redline.reprobe8.inference.InferencePromptRelay
import com.redline.reprobe8.llm.AutoFallbackLlmClient
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.llm.DelegatingLlmClient
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmProviderKind
import com.redline.reprobe8.llm.LlmProviderMode
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.llm.selectProviders
import com.redline.reprobe8.network.NetworkPlugin
import com.redline.reprobe8.plugin.CaptureLockerController
import com.redline.reprobe8.plugin.CaptureRelay
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ReInputRelay
import com.redline.reprobe8.plugin.captureInferencePrompt
import com.redline.reprobe8.re.RePlugin
import com.redline.reprobe8.selfdiag.HostTelemetryCollector
import com.redline.reprobe8.selfdiag.SelfDiagPlugin
import com.redline.reprobe8.selfdiag.buildSelfDiagReport
import com.redline.reprobe8.safetyModeFor
import com.redline.reprobe8.tether.TetherServer
import com.redline.reprobe8.ui.CaptureLockerSheet
import com.redline.reprobe8.ui.HomeGridScreen
import com.redline.reprobe8.ui.ModeDetailScreen
import com.redline.reprobe8.ui.SettingsSheet
import com.redline.reprobe8.ui.theme.ReProbeTheme
import com.redline.reprobe8.usb.UsbPlugin
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
    val sharedBaseUrl = remember { MutableStateFlow(DEFAULT_LLM_BASE_URL) }
    LaunchedEffect(settingsRepository) {
        settingsRepository.llmBaseUrl.collect { sharedBaseUrl.value = it }
    }
    val llmBaseUrl by sharedBaseUrl.collectAsStateWithLifecycle()
    val providerMode by settingsRepository.llmProviderMode.collectAsStateWithLifecycle(
        initialValue = LlmProviderMode.AUTO,
    )

    // Retained across Activity recreation so USB HID attach/config changes
    // never close clients underneath a retained InferenceViewModel.
    val retainedClients: RetainedLlmClients = viewModel()
    val localLlmClient = retainedClients.localClient(llmBaseUrl)
    val nanoManager = retainedClients.nanoManager()
    val nanoClient = retainedClients.nanoClient()
    val nanoState by nanoManager.state.collectAsStateWithLifecycle(
        initialValue = nanoManager.state.value,
    )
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
    val currentInferenceClient: LlmClientApi = when (selection.inference) {
        LlmProviderKind.GEMINI_NANO ->
            if (providerMode == LlmProviderMode.AUTO) autoClient else nanoClient

        LlmProviderKind.LOCAL_SERVER -> localLlmClient
    }
    val currentHackingClient: LlmClientApi = when (selection.hacking) {
        LlmProviderKind.GEMINI_NANO ->
            if (providerMode == LlmProviderMode.AUTO) autoClient else nanoClient

        LlmProviderKind.LOCAL_SERVER -> localLlmClient
    }

    // Stable holders retained across Activity recreation so a retained
    // InferenceViewModel never stays bound to closed composition-scoped clients.
    val inferenceClient = retainedClients.inferenceClient(currentInferenceClient)
    val hackingClient = retainedClients.hackingClient(currentHackingClient)
    SideEffect {
        inferenceClient.update(currentInferenceClient)
        hackingClient.update(currentHackingClient)
    }

    val sharedServerStatus = remember { MutableStateFlow(ServerStatus.OFFLINE) }
    val sharedProviderInfo = remember { MutableStateFlow(inferenceClient.providerInfo) }
    LaunchedEffect(inferenceClient, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                inferenceClient.healthFlow().collect { sharedServerStatus.value = it }
            }
            launch {
                inferenceClient.providerInfoFlow().collect { sharedProviderInfo.value = it }
            }
        }
    }
    val serverStatus by sharedServerStatus.collectAsStateWithLifecycle()
    val llmProviderInfo by sharedProviderInfo.collectAsStateWithLifecycle()

    var selectedModeName by rememberSaveable { mutableStateOf<String?>(null) }
    val showSettingsState = rememberSaveable { mutableStateOf(false) }
    val showCaptureLockerState = rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val captureLockerController = remember(context) {
        CaptureLockerController(
            CaptureLockerStore(File(context.filesDir, "capture_locker")),
        ).also { CaptureRelay.install(it) }
    }

    val inferencePlugin = remember {
        InferencePlugin(
            client = inferenceClient,
            serverStatusFlow = sharedServerStatus,
            providerInfoFlow = sharedProviderInfo,
            baseUrlFlow = sharedBaseUrl,
            onOpenSettings = { showSettingsState.value = true },
            onRetryConnection = {
                scope.launch {
                    sharedServerStatus.value = inferenceClient.checkHealth()
                    nanoManager.refresh()
                }
            },
        )
    }
    val plugins = remember {
        defaultPlugins(
            inferencePlugin = inferencePlugin,
            selfDiagPlugin = SelfDiagPlugin(llmBaseUrlFlow = sharedBaseUrl),
            usbPlugin = UsbPlugin(),
            hackingPlugin = HackingPlugin(hackingClient),
            networkPlugin = NetworkPlugin(),
            bluetoothPlugin = BluetoothPlugin(),
            cameraPlugin = CameraPlugin(),
            rePlugin = RePlugin(),
        )
    }
    val pluginsByMode = remember(plugins) { plugins.associateBy { it.mode } }
    val tetherServer = remember(context) {
        TetherServer(
            port = 8090,
            snapshotProvider = {
                buildSelfDiagReport(HostTelemetryCollector(context).collect()).toCompactPromptJson()
            },
        )
    }
    val tetherController = remember(tetherServer) { TetherController(tetherServer) }
    var tetherState by remember { mutableStateOf(TetherController.State(running = false, error = null)) }
    var tetherToggleInProgress by remember { mutableStateOf(false) }
    DisposableEffect(tetherServer) {
        onDispose { tetherServer.stop() }
    }

    val selectedPlugin = selectedModeName?.let { modeName ->
        ProbeMode.entries.firstOrNull { it.name == modeName }?.let { pluginsByMode[it] }
    }
    val pendingReInput by ReInputRelay.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingReInput) {
        if (pendingReInput != null) {
            showCaptureLockerState.value = false
            selectedModeName = ProbeMode.RE.name
        }
    }
    when (val plugin = selectedPlugin) {
        null -> HomeGridScreen(
            plugins = plugins,
            serverStatus = serverStatus,
            safetyMode = safetyModeFor(plugins),
            llmBaseUrl = llmBaseUrl,
            llmProviderInfo = llmProviderInfo,
            isUnfolded = isUnfolded,
            onOpenSettings = {
                tetherState = tetherController.refresh()
                showSettingsState.value = true
            },
            onPluginClick = { mode -> selectedModeName = mode.name },
            onOpenLocker = { showCaptureLockerState.value = true },
        )

        else -> {
            val dockedInferenceContent: (@Composable () -> Unit)? =
                if (isUnfolded && plugin.mode != ProbeMode.INFERENCE) {
                    { inferencePlugin.Content(onSendToInference = {}) }
                } else {
                    null
                }
            ModeDetailScreen(
                plugin = plugin,
                isUnfolded = isUnfolded,
                onBack = { selectedModeName = null },
                onOpenLocker = { showCaptureLockerState.value = true },
                onSendToInference = { prompt ->
                    InferencePromptRelay.submit(prompt, inferenceSourceLabel(plugin.mode))
                    selectedModeName = ProbeMode.INFERENCE.name
                },
                onSendToDockedInference = { prompt ->
                    InferencePromptRelay.submit(prompt, inferenceSourceLabel(plugin.mode))
                },
                dockedInferenceContent = dockedInferenceContent,
            )
        }
    }

    if (showCaptureLockerState.value) {
        CaptureLockerSheet(
            controller = captureLockerController,
            onDismiss = { showCaptureLockerState.value = false },
            onOpenInRe = { record ->
                if (captureLockerController.openInRe(record)) {
                    showCaptureLockerState.value = false
                    selectedModeName = ProbeMode.RE.name
                }
            },
            onSendToInference = { record ->
                val bytes = captureLockerController.payloadBytes(record)
                showCaptureLockerState.value = false
                InferencePromptRelay.submit(
                    captureInferencePrompt(record, bytes),
                    "Capture locker",
                )
                selectedModeName = ProbeMode.INFERENCE.name
            },
        )
    }

    if (showSettingsState.value) {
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
            tetherToggleInProgress = tetherToggleInProgress,
            tetherError = tetherState.error,
            onDismiss = { showSettingsState.value = false },
            onSave = { url ->
                scope.launch { settingsRepository.setLlmBaseUrl(url) }
                showSettingsState.value = false
            },
            onToggleTethering = {
                if (!tetherToggleInProgress) {
                    tetherToggleInProgress = true
                    scope.launch {
                        try {
                            tetherState = toggleTetherOnIo(tetherController)
                        } finally {
                            tetherToggleInProgress = false
                        }
                    }
                }
            },
        )
    }
}

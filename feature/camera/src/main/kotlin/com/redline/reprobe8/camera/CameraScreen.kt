package com.redline.reprobe8.camera

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.redline.reprobe8.plugin.CaptureRelay
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.theme.ReProbeColors
import com.redline.reprobe8.plugin.ui.ProbeChoiceChip
import com.redline.reprobe8.plugin.ui.ProbeSectionTitle
import com.redline.reprobe8.plugin.ui.ProbeStatusPill
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine

private const val WIFI_POLL_INTERVAL_MS = 2_000L

@Composable
fun CameraScreen(
    modifier: Modifier = Modifier,
    onSendToInference: (String) -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    val previewView = remember(context, fullscreen) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val textRecognizer = remember { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    val barcodeScanner = remember {
        BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                .build(),
        )
    }

    var permissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, DeclaredPermissions.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionGranted = granted
    }

    var mode by rememberSaveable { mutableStateOf(CameraMode.VIEWFINDER) }
    var lens by rememberSaveable { mutableStateOf(CameraLens.BACK) }
    var status by remember { mutableStateOf<String?>(null) }
    var cameraReady by remember { mutableStateOf(false) }
    var flashAvailable by remember { mutableStateOf(false) }
    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var analysisRef by remember { mutableStateOf<ImageAnalysis?>(null) }
    var providerRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    var zoom by remember { mutableFloatStateOf(0f) }
    var torchOn by rememberSaveable { mutableStateOf(false) }
    var torchStrengthLevel by rememberSaveable { mutableIntStateOf(1) }
    var torchStrengthInitialized by rememberSaveable { mutableStateOf(false) }
    var torchMaxStrengthLevel by remember { mutableIntStateOf(0) }
    var lowLightBoost by rememberSaveable { mutableStateOf(false) }
    var exposureMin by remember { mutableIntStateOf(0) }
    var exposureMax by remember { mutableIntStateOf(0) }
    var ocrText by remember { mutableStateOf("") }
    var barcodeValues by remember { mutableStateOf<List<String>>(emptyList()) }

    val wifiMonitor = remember(context) { WifiConnectionMonitor(context) }
    var locationGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, DeclaredPermissions.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var localNetworkGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 37 ||
                ContextCompat.checkSelfPermission(context, DeclaredPermissions.ACCESS_LOCAL_NETWORK) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var localNetworkPermissionAsked by rememberSaveable { mutableStateOf(false) }
    var connectedWifi by remember { mutableStateOf<ConnectedWifiStatus?>(null) }
    var wifiMessage by remember { mutableStateOf<String?>(null) }
    var clearArPinsNonce by remember { mutableIntStateOf(0) }
    var dropPinNonce by remember { mutableIntStateOf(0) }
    var arTorchOn by rememberSaveable { mutableStateOf(false) }
    var surveyPins by remember { mutableStateOf<List<WifiArSurveyPin>>(emptyList()) }
    var surveyMessage by remember { mutableStateOf<String?>(null) }
    var cameraXReleased by remember { mutableStateOf(false) }

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        locationGranted = granted
    }
    val localNetworkLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        localNetworkGranted = granted
    }

    LaunchedEffect(mode, locationGranted, localNetworkGranted) {
        if (
            mode == CameraMode.WIFI_AR &&
            locationGranted &&
            Build.VERSION.SDK_INT >= 37 &&
            !localNetworkGranted &&
            !localNetworkPermissionAsked
        ) {
            localNetworkPermissionAsked = true
            localNetworkLauncher.launch(DeclaredPermissions.ACCESS_LOCAL_NETWORK)
        }
    }

    LaunchedEffect(mode, locationGranted) {
        if (mode == CameraMode.WIFI_AR && locationGranted) {
            while (isActive) {
                when (val outcome = wifiMonitor.sample()) {
                    is WifiConnectionOutcome.Success -> {
                        connectedWifi = outcome.status
                        wifiMessage = null
                    }
                    is WifiConnectionOutcome.Failure -> {
                        connectedWifi = null
                        wifiMessage = outcome.message
                    }
                }
                delay(WIFI_POLL_INTERVAL_MS)
            }
        } else if (mode == CameraMode.WIFI_AR) {
            connectedWifi = null
            wifiMessage = "Grant location permission for connected Wi-Fi details."
        }
    }

    fun clearReadings() {
        ocrText = ""
        barcodeValues = emptyList()
    }

    DisposableEffect(Unit) {
        onDispose {
            safely { analysisRef?.clearAnalyzer() }
            safely { providerRef?.unbindAll() }
            safely { analysisExecutor.shutdownNow() }
            safely { textRecognizer.close() }
            safely { barcodeScanner.close() }
        }
    }

    LaunchedEffect(permissionGranted, mode, lens, lifecycleOwner, fullscreen, previewView) {
        cameraReady = false
        cameraXReleased = false
        flashAvailable = false
        torchMaxStrengthLevel = 0
        status = null
        cameraRef = null
        if (!permissionGranted) {
            torchOn = false
            safely { analysisRef?.clearAnalyzer() }
            analysisRef = null
            safely { providerRef?.unbindAll() }
            if (mode == CameraMode.WIFI_AR) cameraXReleased = true
            return@LaunchedEffect
        }
        if (mode == CameraMode.WIFI_AR) {
            safely { analysisRef?.clearAnalyzer() }
            analysisRef = null
            safely { providerRef?.unbindAll() }
            cameraRef = null
            torchOn = false
            cameraXReleased = true
            return@LaunchedEffect
        }
        val provider = try {
            awaitCameraProvider(context)
        } catch (error: Exception) {
            status = "CAMERA PROVIDER FAILED // ${error.message ?: error::class.simpleName}"
            torchOn = false
            return@LaunchedEffect
        }
        providerRef = provider
        val selector = when (lens) {
            CameraLens.BACK -> CameraSelector.DEFAULT_BACK_CAMERA
            CameraLens.FRONT -> CameraSelector.DEFAULT_FRONT_CAMERA
        }
        try {
            analysisRef?.clearAnalyzer()
            provider.unbindAll()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = if (CameraTuning.shouldBindImageAnalysis(mode)) {
                ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { useCase ->
                        useCase.setAnalyzer(
                            analysisExecutor,
                            createFrameAnalyzer(
                                mode = mode,
                                textRecognizer = textRecognizer,
                                barcodeScanner = barcodeScanner,
                                mainExecutor = mainExecutor,
                                onOcrText = { text -> mainExecutor.execute { ocrText = text } },
                                onBarcodes = { values -> mainExecutor.execute { barcodeValues = values } },
                            ),
                        )
                    }
            } else {
                null
            }
            analysisRef = analysis
            val camera = if (analysis != null) {
                provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
            } else {
                provider.bindToLifecycle(lifecycleOwner, selector, preview)
            }
            cameraRef = camera
            val info = camera.cameraInfo
            val hasFlash = runCatching { info.hasFlashUnit() }.getOrDefault(false)
            flashAvailable = hasFlash
            val strengthSupported = runCatching { info.isTorchStrengthSupported }.getOrDefault(false)
            val maxStrength = if (strengthSupported) {
                runCatching { info.maxTorchStrengthLevel }.getOrDefault(0)
            } else {
                0
            }
            torchMaxStrengthLevel = if (strengthSupported && maxStrength >= 1) maxStrength else 0
            if (torchMaxStrengthLevel > 0) {
                val initialLevel = if (!torchStrengthInitialized) {
                    runCatching { info.torchStrengthLevel.value }.getOrNull()
                } else {
                    null
                }
                torchStrengthLevel = CameraTuning.clampTorchStrength(
                    level = initialLevel ?: torchStrengthLevel,
                    maxStrengthLevel = torchMaxStrengthLevel,
                )
                torchStrengthInitialized = true
            }
            torchOn = CameraTuning.torchStateAfterBind(torchOn, hasFlash)
            cameraReady = true
            val range = info.exposureState.exposureCompensationRange
            exposureMin = range.lower
            exposureMax = range.upper
        } catch (error: Exception) {
            safely { analysisRef?.clearAnalyzer() }
            analysisRef = null
            cameraRef = null
            flashAvailable = false
            torchMaxStrengthLevel = 0
            torchOn = false
            status = "CAMERA BIND FAILED // ${error.message ?: error::class.simpleName}"
        }
    }

    LaunchedEffect(cameraReady, zoom) {
        if (cameraReady) {
            safely { cameraRef?.cameraControl?.setLinearZoom(zoom) }
        }
    }

    LaunchedEffect(
        cameraReady,
        mode,
        torchOn,
        torchStrengthLevel,
        torchMaxStrengthLevel,
        lowLightBoost,
        exposureMin,
        exposureMax,
        flashAvailable,
    ) {
        val camera = cameraRef ?: return@LaunchedEffect
        if (!cameraReady) return@LaunchedEffect
        if (torchMaxStrengthLevel >= 1) {
            val level = CameraTuning.clampTorchStrength(torchStrengthLevel, torchMaxStrengthLevel)
            safely { camera.cameraControl.setTorchStrengthLevel(level) }
        }
        val desiredTorch = CameraTuning.shouldEnableTorch(mode, torchOn, flashAvailable)
        safely { camera.cameraControl.enableTorch(desiredTorch) }
        val exposure = CameraTuning.exposureIndexForBoost(
            range = if (exposureMax > exposureMin || exposureMax != 0) exposureMin..exposureMax else null,
            boost = mode == CameraMode.LOW_LIGHT && lowLightBoost,
        )
        safely { camera.cameraControl.setExposureCompensationIndex(exposure ?: 0) }
    }

    BackHandler(enabled = fullscreen) { fullscreen = false }

    if (fullscreen && permissionGranted && mode != CameraMode.WIFI_AR) {
        Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize(),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(5.dp),
                    color = Color.Black.copy(alpha = 0.68f),
                    border = BorderStroke(1.dp, ReProbeColors.Border),
                ) {
                    Text(
                        text = "FULLSCREEN · ${mode.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                Surface(
                    modifier = Modifier.clickable { fullscreen = false },
                    shape = RoundedCornerShape(5.dp),
                    color = Color.Black.copy(alpha = 0.68f),
                    border = BorderStroke(1.dp, ReProbeColors.Crimson.copy(alpha = 0.7f)),
                ) {
                    Text(
                        text = "EXIT FULLSCREEN",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                color = Color.Black.copy(alpha = 0.74f),
                contentColor = ReProbeColors.TextPrimary,
            ) {
                Column(
                    modifier = Modifier
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    if (status != null) {
                        Text(
                            text = status ?: "",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Danger,
                        )
                        Spacer(Modifier.height(4.dp))
                    } else if (!cameraReady) {
                        Text(
                            text = "BINDING CAMERA…",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.Warning,
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    CameraModeControls(
                        mode = mode,
                        cameraReady = cameraReady,
                        flashAvailable = flashAvailable,
                        zoom = zoom,
                        onZoomChange = { zoom = it },
                        torchOn = torchOn,
                        onToggleTorch = { torchOn = !torchOn },
                        torchStrengthLevel = torchStrengthLevel,
                        torchMaxStrengthLevel = torchMaxStrengthLevel,
                        onTorchStrengthChange = { torchStrengthLevel = it },
                        lowLightBoost = lowLightBoost,
                        onToggleBoost = { lowLightBoost = !lowLightBoost },
                        exposureMin = exposureMin,
                        exposureMax = exposureMax,
                        ocrText = ocrText,
                        barcodeValues = barcodeValues,
                        wifiStatus = connectedWifi,
                        wifiMessage = wifiMessage,
                        locationGranted = locationGranted,
                        localNetworkPermissionNeeded = locationGranted &&
                            Build.VERSION.SDK_INT >= 37 &&
                            !localNetworkGranted,
                        onGrantLocation = { locationLauncher.launch(DeclaredPermissions.ACCESS_FINE_LOCATION) },
                        onGrantLocalNetwork = {
                            localNetworkLauncher.launch(DeclaredPermissions.ACCESS_LOCAL_NETWORK)
                        },
                        onClearPins = { clearArPinsNonce++ },
                        onSendToInference = onSendToInference,
                    )
                }
            }
        }
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ReProbeColors.Charcoal)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "CAMERA PROBES",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Crimson,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "Camera workbench",
                    style = MaterialTheme.typography.titleMedium,
                    color = ReProbeColors.TextPrimary,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProbeStatusPill(
                    text = if (permissionGranted) "CAMERA GRANTED" else "CAMERA NEEDED",
                    color = if (permissionGranted) ReProbeColors.Online else ReProbeColors.Warning,
                )
                if (mode == CameraMode.WIFI_AR) {
                    ProbeStatusPill(
                        text = if (locationGranted) "LOCATION GRANTED" else "LOCATION NEEDED",
                        color = if (locationGranted) ReProbeColors.Online else ReProbeColors.Warning,
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProbeStatusPill("ON-DEVICE ML KIT", ReProbeColors.Crimson)
            ProbeStatusPill("NO CAPTURE WRITES", ReProbeColors.TextSecondary)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "WIFI AR auto-pins a Wi-Fi signal snapshot at your ARCore phone pose after each 1 m walked (40 pins max, nearby pins within 2 ft update in place). Preview, OCR/barcode and ARCore run on-device; no frames are saved or uploaded.",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextSecondary,
        )

        if (!permissionGranted) {
            Spacer(Modifier.height(14.dp))
            Button(onClick = { permissionLauncher.launch(DeclaredPermissions.CAMERA) }) {
                Text("GRANT CAMERA ACCESS", style = MaterialTheme.typography.labelMedium, color = Color.White)
            }
            return@Column
        }

        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            CameraMode.entries.forEach { candidate ->
                ProbeChoiceChip(
                    text = candidate.label,
                    selected = candidate == mode,
                    onClick = {
                        mode = candidate
                        val next = CameraTuning.stateAfterModeSwitch(candidate, torchOn, lowLightBoost)
                        torchOn = next.torchOn
                        lowLightBoost = next.lowLightBoost
                        if (candidate == CameraMode.WIFI_AR) {
                            lens = CameraLens.BACK
                        } else {
                            arTorchOn = false
                            surveyPins = emptyList()
                            surveyMessage = null
                        }
                        status = null
                        clearReadings()
                    },
                )
            }
        }
        if (mode != CameraMode.WIFI_AR) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CameraLens.entries.forEach { candidate ->
                    ProbeChoiceChip(
                        text = candidate.label,
                        selected = candidate == lens,
                        onClick = {
                            lens = candidate
                            status = null
                            clearReadings()
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (mode == CameraMode.WIFI_AR) 420.dp else 300.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black),
        ) {
            if (mode == CameraMode.WIFI_AR) {
                if (cameraXReleased) {
                    WifiArView(
                        wifiStatus = connectedWifi,
                        clearPinsNonce = clearArPinsNonce,
                        dropPinNonce = dropPinNonce,
                        arTorchEnabled = arTorchOn,
                        onSurveyPinsChanged = { pins -> surveyPins = pins },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                AndroidView(
                    factory = { previewView },
                    modifier = Modifier.fillMaxSize(),
                )
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clickable { fullscreen = true },
                    shape = RoundedCornerShape(5.dp),
                    color = Color.Black.copy(alpha = 0.68f),
                    border = BorderStroke(1.dp, ReProbeColors.Border),
                ) {
                    Text(
                        text = "FULLSCREEN",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "${mode.label} // ${mode.description}",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextSecondary,
        )
        if (status != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = status ?: "",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.Danger,
            )
        } else if (mode != CameraMode.WIFI_AR) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (cameraReady) "CAMERA BOUND" else "BINDING CAMERA…",
                style = MaterialTheme.typography.labelSmall,
                color = if (cameraReady) ReProbeColors.Online else ReProbeColors.Warning,
            )
        }

        Spacer(Modifier.height(12.dp))
        CameraModeControls(
            mode = mode,
            cameraReady = cameraReady,
            flashAvailable = flashAvailable,
            zoom = zoom,
            onZoomChange = { zoom = it },
            torchOn = torchOn,
            onToggleTorch = { torchOn = !torchOn },
            torchStrengthLevel = torchStrengthLevel,
            torchMaxStrengthLevel = torchMaxStrengthLevel,
            onTorchStrengthChange = { torchStrengthLevel = it },
            lowLightBoost = lowLightBoost,
            onToggleBoost = { lowLightBoost = !lowLightBoost },
            exposureMin = exposureMin,
            exposureMax = exposureMax,
            ocrText = ocrText,
            barcodeValues = barcodeValues,
            wifiStatus = connectedWifi,
            wifiMessage = wifiMessage,
            locationGranted = locationGranted,
            localNetworkPermissionNeeded = locationGranted &&
                Build.VERSION.SDK_INT >= 37 &&
                !localNetworkGranted,
            onGrantLocation = { locationLauncher.launch(DeclaredPermissions.ACCESS_FINE_LOCATION) },
            onGrantLocalNetwork = {
                localNetworkLauncher.launch(DeclaredPermissions.ACCESS_LOCAL_NETWORK)
            },
            onClearPins = {
                clearArPinsNonce++
                surveyPins = emptyList()
                surveyMessage = null
            },
            onSendToInference = onSendToInference,
            arTorchOn = arTorchOn,
            onToggleArTorch = { arTorchOn = !arTorchOn },
            surveyPinCount = surveyPins.size,
            surveyMessage = surveyMessage,
            onDropPin = { dropPinNonce++ },
            onSaveSurvey = {
                val report = buildWifiArSurveyReport(surveyPins, System.currentTimeMillis())
                val saved = CaptureRelay.saveText(
                    mode = "CAMERA",
                    title = "Wi-Fi AR survey · ${surveyPins.size} pins",
                    text = report.toCompactPromptJson(),
                    mimeType = "application/json",
                    tags = listOf("wifi-ar", "survey"),
                )
                surveyMessage = if (saved != null) {
                    "SURVEY SAVED TO LOCKER"
                } else {
                    "LOCKER UNAVAILABLE"
                }
            },
            onSendSurveyToInference = {
                val report = buildWifiArSurveyReport(surveyPins, System.currentTimeMillis())
                onSendToInference(report.toCompactPromptJson())
            },
        )

        Spacer(Modifier.height(14.dp))
        Text(
            text = "Camera analysis is passive and read-only. Torch and low-light exposure boost are independent controls available in VIEWFINDER / NV LOW LIGHT; torch intensity is adjustable when supported and torch requires an available flash unit. Mode or lens changes clear live readings.",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }
}


@Composable
private fun TorchToggleButton(
    cameraReady: Boolean,
    flashAvailable: Boolean,
    torchOn: Boolean,
    onToggleTorch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = when {
        !cameraReady -> "TORCH OFF"
        !flashAvailable -> "TORCH UNAVAILABLE"
        torchOn -> "TORCH ON — TAP TO TURN OFF"
        else -> "ENABLE TORCH"
    }
    Button(
        onClick = onToggleTorch,
        enabled = cameraReady && flashAvailable,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
        )
    }
}

@Composable
private fun TorchIntensityControl(
    cameraReady: Boolean,
    flashAvailable: Boolean,
    torchStrengthLevel: Int,
    torchMaxStrengthLevel: Int,
    onTorchStrengthChange: (Int) -> Unit,
) {
    val sliderMax = torchMaxStrengthLevel.coerceAtLeast(2)
    val effectiveLevel = CameraTuning.clampTorchStrength(torchStrengthLevel, torchMaxStrengthLevel)
    val intensityDetail = when {
        !cameraReady || !flashAvailable -> "UNAVAILABLE"
        torchMaxStrengthLevel <= 0 -> "UNSUPPORTED"
        torchMaxStrengthLevel == 1 -> "FIXED"
        else -> "LEVEL $effectiveLevel / $torchMaxStrengthLevel"
    }
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "TORCH INTENSITY",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = intensityDetail,
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }
    Slider(
        value = if (torchMaxStrengthLevel >= 1) effectiveLevel.toFloat() else 1f,
        onValueChange = { value ->
            onTorchStrengthChange(
                CameraTuning.clampTorchStrength(value.roundToInt(), torchMaxStrengthLevel),
            )
        },
        valueRange = 1f..sliderMax.toFloat(),
        steps = (torchMaxStrengthLevel - 2).coerceAtLeast(0),
        enabled = cameraReady && flashAvailable && torchMaxStrengthLevel > 1,
    )
}

@Composable
private fun CameraModeControls(
    mode: CameraMode,
    cameraReady: Boolean,
    flashAvailable: Boolean,
    zoom: Float,
    onZoomChange: (Float) -> Unit,
    torchOn: Boolean,
    onToggleTorch: () -> Unit,
    torchStrengthLevel: Int,
    torchMaxStrengthLevel: Int,
    onTorchStrengthChange: (Int) -> Unit,
    lowLightBoost: Boolean,
    onToggleBoost: () -> Unit,
    exposureMin: Int,
    exposureMax: Int,
    ocrText: String,
    barcodeValues: List<String>,
    wifiStatus: ConnectedWifiStatus?,
    wifiMessage: String?,
    locationGranted: Boolean,
    localNetworkPermissionNeeded: Boolean,
    onGrantLocation: () -> Unit,
    onGrantLocalNetwork: () -> Unit,
    onClearPins: () -> Unit,
    onSendToInference: (String) -> Unit,
    arTorchOn: Boolean = false,
    onToggleArTorch: () -> Unit = {},
    surveyPinCount: Int = 0,
    surveyMessage: String? = null,
    onDropPin: () -> Unit = {},
    onSaveSurvey: () -> Unit = {},
    onSendSurveyToInference: () -> Unit = {},
) {
    when (mode) {
        CameraMode.VIEWFINDER -> {
            ProbeSectionTitle("VIEWFINDER", "ZOOM ${(zoom * 100).toInt()}%")
            Slider(
                value = zoom,
                onValueChange = onZoomChange,
                valueRange = 0f..1f,
            )
            TorchToggleButton(
                cameraReady = cameraReady,
                flashAvailable = flashAvailable,
                torchOn = torchOn,
                onToggleTorch = onToggleTorch,
                modifier = Modifier.fillMaxWidth(),
            )
            TorchIntensityControl(
                cameraReady = cameraReady,
                flashAvailable = flashAvailable,
                torchStrengthLevel = torchStrengthLevel,
                torchMaxStrengthLevel = torchMaxStrengthLevel,
                onTorchStrengthChange = onTorchStrengthChange,
            )
        }

        CameraMode.OCR_BARCODE -> {
            ProbeSectionTitle("OCR / BARCODE", "ON-DEVICE")
            ResultPanel(
                lines = listOf(
                    "TEXT: ${ocrText.ifBlank { "No text recognized yet." }}",
                    "BARCODES: ${if (barcodeValues.isEmpty()) "None detected yet." else barcodeValues.joinToString(" | ")}",
                ),
            )
            Spacer(Modifier.height(8.dp))
            val hasReadings = ocrText.isNotBlank() || barcodeValues.isNotEmpty()
            Button(
                onClick = { onSendToInference(buildCameraOcrReport(ocrText, barcodeValues)) },
                enabled = hasReadings,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "SEND OCR / BARCODE TO INFERENCE",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                )
            }
        }

        CameraMode.LOW_LIGHT -> {
            ProbeSectionTitle("NV LOW LIGHT BOOST", "EXPOSURE $exposureMin..$exposureMax")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onToggleBoost,
                    enabled = cameraReady,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = if (lowLightBoost) "BOOST ON — TAP TO RESET" else "ENABLE LOW LIGHT BOOST",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
                TorchToggleButton(
                    cameraReady = cameraReady,
                    flashAvailable = flashAvailable,
                    torchOn = torchOn,
                    onToggleTorch = onToggleTorch,
                    modifier = Modifier.weight(1f),
                )
            }
            TorchIntensityControl(
                cameraReady = cameraReady,
                flashAvailable = flashAvailable,
                torchStrengthLevel = torchStrengthLevel,
                torchMaxStrengthLevel = torchMaxStrengthLevel,
                onTorchStrengthChange = onTorchStrengthChange,
            )
        }

        CameraMode.WIFI_AR -> {
            ProbeSectionTitle("WIFI AR SURVEY", "${pinsDetail(surveyPinCount)} · ${wifiStatus?.ssid ?: "CONNECTED WI-FI"}")
            Text(
                text = "Walk with the phone; a pin records the connected Wi-Fi snapshot at your ARCore phone pose after each 1 m walked (40 pins max). Pins within 2 ft merge in place, DROP PIN places one manually, compact RSSI pills expand near the crosshair or when tapped, and the 2D minimap tracks walk path and BSSID roams. AR TORCH keeps visual SLAM tracking alive in dim rooms.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
            Spacer(Modifier.height(6.dp))
            if (!locationGranted) {
                Button(onClick = onGrantLocation) {
                    Text("GRANT LOCATION FOR WI-FI INFO", style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
            } else if (wifiStatus != null) {
                Text(
                    text = "HERE · ${wifiStatus.ssid} · RSSI ${wifiStatus.rssi} dBm · LATENCY ${WifiSignalAr.formatLatency(wifiStatus.latencyMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = wifiSignalColor(wifiStatus.rssi),
                )
                val telemetry = buildList {
                    if (wifiStatus.wifiStandard != "Unknown") add(wifiStatus.wifiStandard)
                    if (wifiStatus.channelWidthMhz > 0) add("${wifiStatus.channelWidthMhz} MHz")
                    if (wifiStatus.txLinkSpeedMbps > 0) add("TX ${wifiStatus.txLinkSpeedMbps} Mbps")
                    if (wifiStatus.rxLinkSpeedMbps > 0) add("RX ${wifiStatus.rxLinkSpeedMbps} Mbps")
                    wifiStatus.rttDistanceMm?.let { add("RTT $it mm") }
                }
                if (telemetry.isNotEmpty()) {
                    Text(
                        text = telemetry.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                    )
                }
            } else if (wifiMessage != null) {
                Text(
                    text = wifiMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Danger,
                )
            }
            if (locationGranted && localNetworkPermissionNeeded) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Local network permission is denied; gateway latency is unavailable. RSSI still works.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Warning,
                )
                TextButton(onClick = onGrantLocalNetwork) {
                    Text(
                        text = "GRANT LOCAL NETWORK FOR LATENCY",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Crimson,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onDropPin,
                    enabled = wifiStatus != null,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text("DROP PIN", style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
                ProbeChoiceChip(
                    text = if (arTorchOn) "AR TORCH ON" else "AR TORCH OFF",
                    selected = arTorchOn,
                    onClick = onToggleArTorch,
                )
                TextButton(onClick = onClearPins) {
                    Text(
                        text = "CLEAR PINS",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Crimson,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onSaveSurvey,
                    enabled = surveyPinCount > 0,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text("SAVE SURVEY", style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
                Button(
                    onClick = onSendSurveyToInference,
                    enabled = surveyPinCount > 0,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text("SEND TO INFERENCE", style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
            }
            surveyMessage?.let { message ->
                Spacer(Modifier.height(3.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Warning,
                )
            }
        }
    }
}

private fun createFrameAnalyzer(
    mode: CameraMode,
    textRecognizer: TextRecognizer,
    barcodeScanner: BarcodeScanner,
    mainExecutor: Executor,
    onOcrText: (String) -> Unit,
    onBarcodes: (List<String>) -> Unit,
): ImageAnalysis.Analyzer {
    val ocrThrottle = FrameThrottle(300L)
    return ImageAnalysis.Analyzer { image: ImageProxy ->
        when (mode) {
            CameraMode.OCR_BARCODE -> {
                val mediaImage = image.image
                if (mediaImage == null) {
                    image.close()
                } else {
                    val now = SystemClock.elapsedRealtime()
                    if (!ocrThrottle.shouldProcess(now)) {
                        image.close()
                    } else {
                        val input = runCatching {
                            InputImage.fromMediaImage(mediaImage, image.imageInfo.rotationDegrees)
                        }.getOrNull()
                        if (input == null) {
                            image.close()
                        } else {
                            val remaining = AtomicInteger(2)
                            val done = Runnable {
                                if (remaining.decrementAndGet() == 0) image.close()
                            }
                            textRecognizer.process(input)
                                .addOnSuccessListener(mainExecutor) { result -> onOcrText(result.text) }
                                .addOnCompleteListener(mainExecutor) { done.run() }
                            barcodeScanner.process(input)
                                .addOnSuccessListener(mainExecutor) { codes ->
                                    onBarcodes(codes.mapNotNull { it.rawValue ?: it.displayValue })
                                }
                                .addOnCompleteListener(mainExecutor) { done.run() }
                        }
                    }
                }
            }

            else -> image.close()
        }
    }
}

private suspend fun awaitCameraProvider(context: Context): ProcessCameraProvider =
    suspendCancellableCoroutine { continuation ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                try {
                    if (continuation.isActive) continuation.resume(future.get())
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

@Composable
private fun ResultPanel(lines: List<String>) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(7.dp),
        color = ReProbeColors.Steel,
        border = BorderStroke(1.dp, ReProbeColors.Border),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            lines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 16.sp,
                    ),
                    color = ReProbeColors.TextSecondary,
                )
                Spacer(Modifier.height(3.dp))
            }
        }
    }
}

private fun pinsDetail(count: Int): String =
    "$count PIN${if (count == 1) "" else "S"}"

private inline fun safely(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
        // Best-effort cleanup/control call.
    }
}

package com.redline.reprobe8.camera

import android.content.Context
import android.content.pm.PackageManager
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
import androidx.compose.runtime.rememberCoroutineScope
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
import com.redline.reprobe8.plugin.theme.ReProbeColors
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

@Composable
fun CameraScreen(modifier: Modifier = Modifier) {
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
            ContextCompat.checkSelfPermission(context, PERMISSION_CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionGranted = granted
    }

    var mode by rememberSaveable { mutableStateOf(CameraMode.PCB_LOUPE) }
    var lens by rememberSaveable { mutableStateOf(CameraLens.BACK) }
    var status by remember { mutableStateOf<String?>(null) }
    var cameraReady by remember { mutableStateOf(false) }
    var flashAvailable by remember { mutableStateOf(false) }
    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var analysisRef by remember { mutableStateOf<ImageAnalysis?>(null) }
    var providerRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    var zoom by remember { mutableFloatStateOf(0f) }
    var torchOn by rememberSaveable { mutableStateOf(false) }
    var lowLightBoost by rememberSaveable { mutableStateOf(false) }
    var exposureMin by remember { mutableIntStateOf(0) }
    var exposureMax by remember { mutableIntStateOf(0) }
    var ocrText by remember { mutableStateOf("") }
    var barcodeValues by remember { mutableStateOf<List<String>>(emptyList()) }

    val wifiScanner = remember(context) { WifiArScanner(context) }
    val scope = rememberCoroutineScope()
    var locationGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, PERMISSION_ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var wifiNetworks by remember { mutableStateOf<List<WifiSignal>>(emptyList()) }
    var wifiScanning by remember { mutableStateOf(false) }
    var wifiError by remember { mutableStateOf<String?>(null) }

    fun runWifiScan(triggerScan: Boolean) {
        if (wifiScanning) return
        wifiScanning = true
        wifiError = null
        scope.launch {
            when (val outcome = wifiScanner.scan(triggerScan = triggerScan)) {
                is WifiScanOutcome.Success -> {
                    wifiNetworks = outcome.networks
                    wifiError = null
                }
                is WifiScanOutcome.Failure -> {
                    wifiNetworks = emptyList()
                    wifiError = outcome.message
                }
            }
            wifiScanning = false
        }
    }

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        locationGranted = granted
        if (granted && mode == CameraMode.WIFI_AR) runWifiScan(triggerScan = false)
    }

    LaunchedEffect(mode, locationGranted) {
        if (mode == CameraMode.WIFI_AR && locationGranted && wifiNetworks.isEmpty() && !wifiScanning) {
            runWifiScan(triggerScan = false)
        }
    }

    fun clearReadings() {
        ocrText = ""
        barcodeValues = emptyList()
        wifiNetworks = emptyList()
        wifiError = null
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
        flashAvailable = false
        status = null
        cameraRef = null
        if (!permissionGranted) {
            torchOn = false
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
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(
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
            analysisRef = analysis
            val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
            cameraRef = camera
            val hasFlash = runCatching { camera.cameraInfo.hasFlashUnit() }.getOrDefault(false)
            flashAvailable = hasFlash
            torchOn = CameraTuning.torchStateAfterBind(torchOn, hasFlash)
            cameraReady = true
            val range = camera.cameraInfo.exposureState.exposureCompensationRange
            exposureMin = range.lower
            exposureMax = range.upper
        } catch (error: Exception) {
            safely { analysisRef?.clearAnalyzer() }
            analysisRef = null
            cameraRef = null
            flashAvailable = false
            torchOn = false
            status = "CAMERA BIND FAILED // ${error.message ?: error::class.simpleName}"
        }
    }

    LaunchedEffect(cameraReady, zoom) {
        if (cameraReady) {
            safely { cameraRef?.cameraControl?.setLinearZoom(zoom) }
        }
    }

    LaunchedEffect(cameraReady, mode, torchOn, lowLightBoost, exposureMin, exposureMax, flashAvailable) {
        val camera = cameraRef ?: return@LaunchedEffect
        if (!cameraReady) return@LaunchedEffect
        val desiredTorch = CameraTuning.shouldEnableTorch(mode, torchOn, flashAvailable)
        safely { camera.cameraControl.enableTorch(desiredTorch) }
        val exposure = CameraTuning.exposureIndexForBoost(
            range = if (exposureMax > exposureMin || exposureMax != 0) exposureMin..exposureMax else null,
            boost = mode == CameraMode.LOW_LIGHT && lowLightBoost,
        )
        safely { camera.cameraControl.setExposureCompensationIndex(exposure ?: 0) }
    }

    BackHandler(enabled = fullscreen) { fullscreen = false }

    if (fullscreen && permissionGranted) {
        Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize(),
            )
            if (mode == CameraMode.WIFI_AR && cameraReady) {
                WifiArOverlay(
                    networks = wifiNetworks,
                    scanning = wifiScanning,
                    error = wifiError,
                    topInset = 48.dp,
                )
            }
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
                        lowLightBoost = lowLightBoost,
                        onToggleBoost = { lowLightBoost = !lowLightBoost },
                        exposureMin = exposureMin,
                        exposureMax = exposureMax,
                        ocrText = ocrText,
                        barcodeValues = barcodeValues,
                        wifiNetworks = wifiNetworks,
                        wifiScanning = wifiScanning,
                        wifiError = wifiError,
                        locationGranted = locationGranted,
                        onGrantLocation = { locationLauncher.launch(PERMISSION_ACCESS_FINE_LOCATION) },
                        onScanWifi = { runWifiScan(triggerScan = true) },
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
                    text = "CameraX workbench",
                    style = MaterialTheme.typography.titleMedium,
                    color = ReProbeColors.TextPrimary,
                )
            }
            StatusPill(
                text = if (permissionGranted) "CAMERA GRANTED" else "CAMERA NEEDED",
                color = if (permissionGranted) ReProbeColors.Online else ReProbeColors.Warning,
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill("ON-DEVICE ML KIT", ReProbeColors.Crimson)
            StatusPill("NO CAPTURE WRITES", ReProbeColors.TextSecondary)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Preview, OCR/barcode, Wi-Fi scan data and AR markers run on-device. No frames are saved or uploaded.",
            style = MaterialTheme.typography.bodySmall,
            color = ReProbeColors.TextSecondary,
        )

        if (!permissionGranted) {
            Spacer(Modifier.height(14.dp))
            Button(onClick = { permissionLauncher.launch(PERMISSION_CAMERA) }) {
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
                ChoiceChip(
                    text = candidate.label,
                    selected = candidate == mode,
                    onClick = {
                        mode = candidate
                        val next = CameraTuning.stateAfterModeSwitch(candidate, torchOn, lowLightBoost)
                        torchOn = next.torchOn
                        lowLightBoost = next.lowLightBoost
                        status = null
                        clearReadings()
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            CameraLens.entries.forEach { candidate ->
                ChoiceChip(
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

        Spacer(Modifier.height(12.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black),
        ) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize(),
            )
            if (mode == CameraMode.WIFI_AR && cameraReady) {
                WifiArOverlay(
                    networks = wifiNetworks,
                    scanning = wifiScanning,
                    error = wifiError,
                    topInset = 8.dp,
                )
            }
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
        } else {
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
            lowLightBoost = lowLightBoost,
            onToggleBoost = { lowLightBoost = !lowLightBoost },
            exposureMin = exposureMin,
            exposureMax = exposureMax,
            ocrText = ocrText,
            barcodeValues = barcodeValues,
            wifiNetworks = wifiNetworks,
            wifiScanning = wifiScanning,
            wifiError = wifiError,
            locationGranted = locationGranted,
            onGrantLocation = { locationLauncher.launch(PERMISSION_ACCESS_FINE_LOCATION) },
            onScanWifi = { runWifiScan(triggerScan = true) },
        )

        Spacer(Modifier.height(14.dp))
        Text(
            text = "Camera analysis is passive and read-only. Torch and low-light exposure boost are independent controls available in PCB LOUPE / NV LOW LIGHT; torch requires an available flash unit. Mode or lens changes clear live readings.",
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }
}


@Composable
private fun TorchButton(
    cameraReady: Boolean,
    flashAvailable: Boolean,
    torchOn: Boolean,
    onToggleTorch: () -> Unit,
) {
    val label = when {
        !cameraReady -> "TORCH OFF"
        !flashAvailable -> "TORCH UNAVAILABLE"
        torchOn -> "TORCH ON"
        else -> "TORCH OFF"
    }
    TextButton(onClick = onToggleTorch, enabled = cameraReady && flashAvailable) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = when {
                !cameraReady || !flashAvailable -> ReProbeColors.TextSecondary
                torchOn -> ReProbeColors.Warning
                else -> ReProbeColors.Crimson
            },
        )
    }
}

@Composable
internal fun WifiArOverlay(
    networks: List<WifiSignal>,
    scanning: Boolean,
    error: String?,
    topInset: Dp,
    modifier: Modifier = Modifier,
) {
    val markers = remember(networks) { WifiSignalAr.layout(networks) }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val previewWidth = maxWidth
        val previewHeight = maxHeight
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val reticleColor = Color.White.copy(alpha = 0.40f)
            val reticleStroke = 1.5.dp.toPx()
            drawCircle(
                color = reticleColor,
                radius = size.minDimension * 0.12f,
                center = Offset(cx, cy),
                style = Stroke(width = reticleStroke),
            )
            drawCircle(
                color = reticleColor.copy(alpha = 0.25f),
                radius = size.minDimension * 0.24f,
                center = Offset(cx, cy),
                style = Stroke(width = 1.dp.toPx()),
            )
            val arm = size.minDimension * 0.035f
            drawLine(reticleColor, Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = reticleStroke)
            drawLine(reticleColor, Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = reticleStroke)

            for (marker in markers) {
                val color = wifiSignalColor(marker.signal.rssi)
                val x = size.width * marker.x
                val y = size.height * marker.y
                val radius = 9.dp.toPx() + WifiSignalAr.signalLevel(marker.signal.rssi) * 2.dp.toPx()
                drawCircle(color.copy(alpha = 0.18f), radius = radius * 1.8f, center = Offset(x, y))
                drawCircle(
                    color = color,
                    radius = radius,
                    center = Offset(x, y),
                    style = Stroke(width = 2.dp.toPx()),
                )
                drawCircle(
                    color = color.copy(alpha = 0.55f),
                    radius = radius * 0.45f,
                    center = Offset(x, y),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }

        Surface(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = topInset, start = 8.dp, end = 8.dp),
            shape = RoundedCornerShape(5.dp),
            color = Color.Black.copy(alpha = 0.68f),
            border = BorderStroke(1.dp, ReProbeColors.Border),
        ) {
            Text(
                text = if (scanning) "WI-FI AR · SCANNING…" else "WI-FI AR · ${networks.size} NETWORKS",
                style = MaterialTheme.typography.labelSmall,
                color = if (scanning) ReProbeColors.Warning else ReProbeColors.TextPrimary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }

        if (markers.isEmpty() && !scanning) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp),
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, ReProbeColors.Border),
            ) {
                Text(
                    text = error ?: "NO WI-FI SCAN RESULTS",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (error != null) ReProbeColors.Danger else ReProbeColors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                )
            }
        }

        val twoColumns = previewWidth >= 300.dp
        val cardWidth = if (twoColumns) {
            minOf(166.dp, ((previewWidth - 24.dp) / 2).coerceAtLeast(110.dp))
        } else {
            (previewWidth - 16.dp).coerceAtLeast(110.dp)
        }
        markers.forEach { marker ->
            val color = wifiSignalColor(marker.signal.rssi)
            val anchorY = previewHeight * marker.y
            val cardX = if (twoColumns && marker.x >= 0.5f) {
                previewWidth - cardWidth - 6.dp
            } else {
                6.dp
            }
            val maxCardY = (previewHeight - 44.dp).coerceAtLeast(4.dp)
            val cardY = (anchorY + 16.dp).coerceIn(4.dp, maxCardY)
            Surface(
                modifier = Modifier
                    .offset(x = cardX, y = cardY)
                    .width(cardWidth),
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, color.copy(alpha = 0.75f)),
            ) {
                Column(modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = marker.signal.ssid,
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "${marker.signal.rssi} dBm",
                            style = MaterialTheme.typography.labelSmall,
                            color = color,
                        )
                    }
                    Text(
                        text = "${marker.signal.bssid} · ${WifiSignalAr.bandLabel(marker.signal.frequencyMhz)} · ch ${WifiSignalAr.channelForFrequency(marker.signal.frequencyMhz)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun wifiSignalColor(rssi: Int): Color = when (WifiSignalAr.signalLevel(rssi)) {
    3, 4 -> ReProbeColors.Online
    1, 2 -> ReProbeColors.Warning
    else -> ReProbeColors.Danger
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
    lowLightBoost: Boolean,
    onToggleBoost: () -> Unit,
    exposureMin: Int,
    exposureMax: Int,
    ocrText: String,
    barcodeValues: List<String>,
    wifiNetworks: List<WifiSignal>,
    wifiScanning: Boolean,
    wifiError: String?,
    locationGranted: Boolean,
    onGrantLocation: () -> Unit,
    onScanWifi: () -> Unit,
) {
    when (mode) {
        CameraMode.PCB_LOUPE -> {
            SectionTitle("PCB LOUPE", "ZOOM ${(zoom * 100).toInt()}%")
            Slider(
                value = zoom,
                onValueChange = onZoomChange,
                valueRange = 0f..1f,
            )
            TorchButton(
                cameraReady = cameraReady,
                flashAvailable = flashAvailable,
                torchOn = torchOn,
                onToggleTorch = onToggleTorch,
            )
        }

        CameraMode.OCR_BARCODE -> {
            SectionTitle("OCR / BARCODE", "ON-DEVICE")
            ResultPanel(
                lines = listOf(
                    "TEXT: ${ocrText.ifBlank { "No text recognized yet." }}",
                    "BARCODES: ${if (barcodeValues.isEmpty()) "None detected yet." else barcodeValues.joinToString(" | ")}",
                ),
            )
        }

        CameraMode.LOW_LIGHT -> {
            SectionTitle("NV LOW LIGHT BOOST", "EXPOSURE $exposureMin..$exposureMax")
            Button(
                onClick = onToggleBoost,
                enabled = cameraReady,
            ) {
                Text(
                    text = if (lowLightBoost) "BOOST ON — TAP TO RESET" else "ENABLE LOW LIGHT BOOST",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                )
            }
            Spacer(Modifier.height(6.dp))
            TorchButton(
                cameraReady = cameraReady,
                flashAvailable = flashAvailable,
                torchOn = torchOn,
                onToggleTorch = onToggleTorch,
            )
        }

        CameraMode.WIFI_AR -> {
            SectionTitle("WI-FI AR OVERLAY", "${wifiNetworks.size} NETWORKS")
            Text(
                text = "RSSI-ranked access point markers are overlaid on the camera view. No bearing or direction is inferred.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
            Spacer(Modifier.height(6.dp))
            if (!locationGranted) {
                Button(onClick = onGrantLocation) {
                    Text("GRANT LOCATION FOR WI-FI SCAN", style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
            } else {
                Button(onClick = onScanWifi, enabled = !wifiScanning) {
                    Text(
                        text = if (wifiScanning) "SCANNING WI-FI…" else "SCAN WI-FI",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
            }
            if (wifiError != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = wifiError,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Danger,
                )
            } else if (wifiNetworks.isEmpty() && !wifiScanning && locationGranted) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "No Wi-Fi scan results yet — tap SCAN WI-FI.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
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
private fun ChoiceChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = if (selected) ReProbeColors.Crimson else ReProbeColors.Charcoal,
        border = BorderStroke(1.dp, if (selected) ReProbeColors.Crimson else ReProbeColors.Border),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) Color.White else ReProbeColors.TextSecondary,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun SectionTitle(title: String, detail: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.Crimson,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = detail,
            style = MaterialTheme.typography.labelSmall,
            color = ReProbeColors.TextSecondary,
        )
    }
    Spacer(Modifier.height(7.dp))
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

@Composable
private fun StatusPill(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = color.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.55f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontSize = 9.sp,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
        )
    }
}

private inline fun safely(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
        // Best-effort cleanup/control call.
    }
}

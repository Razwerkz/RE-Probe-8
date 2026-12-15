package com.redline.reprobe8.camera

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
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
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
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
    var externalAvailable by remember { mutableStateOf(false) }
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
    var luminance by remember { mutableStateOf(LuminanceStats(0.0, 0.0)) }
    var irFrame by remember { mutableStateOf<IrFrameSnapshot?>(null) }
    val pwmTrace = remember { PwmTrace(capacity = 120) }
    var pwmPoints by remember { mutableStateOf<List<Float>>(emptyList()) }

    fun clearReadings() {
        ocrText = ""
        barcodeValues = emptyList()
        luminance = LuminanceStats(0.0, 0.0)
        irFrame = null
        pwmTrace.clear()
        pwmPoints = emptyList()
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
        val infos = runCatching { provider.availableCameraInfos }.getOrDefault(emptyList())
        val hasExternal = infos.any { it.lensFacing == CameraSelector.LENS_FACING_EXTERNAL }
        externalAvailable = hasExternal
        if (lens == CameraLens.EXTERNAL && !hasExternal) {
            safely { analysisRef?.clearAnalyzer() }
            analysisRef = null
            safely { provider.unbindAll() }
            torchOn = false
            status = "UVC / EXTERNAL camera is not exposed by Android on this device."
            return@LaunchedEffect
        }
        val selector = when (lens) {
            CameraLens.BACK -> CameraSelector.DEFAULT_BACK_CAMERA
            CameraLens.FRONT -> CameraSelector.DEFAULT_FRONT_CAMERA
            CameraLens.EXTERNAL -> CameraSelector.Builder()
                .addCameraFilter { cameraInfos ->
                    cameraInfos.filter { it.lensFacing == CameraSelector.LENS_FACING_EXTERNAL }
                }
                .build()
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
                    onLuminance = { stats -> mainExecutor.execute { luminance = stats } },
                    onIrFrame = { frame -> mainExecutor.execute { irFrame = frame } },
                    irExternalInput = lens == CameraLens.EXTERNAL,
                    onPwmSample = { sample ->
                        mainExecutor.execute {
                            pwmTrace.add(sample)
                            pwmPoints = pwmTrace.normalizedPoints()
                        }
                    },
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
            if (mode == CameraMode.NIR_UVC && cameraReady) {
                IrPreviewOverlay(
                    frame = irFrame,
                    mirrored = lens == CameraLens.FRONT,
                    externalInput = lens == CameraLens.EXTERNAL,
                    externalAvailable = externalAvailable,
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
                        luminance = luminance,
                        pwmPoints = pwmPoints,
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
            text = "Preview, OCR/barcode and luminance analysis run on-device. No frames are saved or uploaded.",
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
        Spacer(Modifier.height(4.dp))
        Text(
            text = "UVC / external camera: ${if (externalAvailable) "AVAILABLE" else "NOT EXPOSED"}",
            style = MaterialTheme.typography.labelSmall,
            color = if (externalAvailable) ReProbeColors.Online else ReProbeColors.TextSecondary,
        )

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
            if (mode == CameraMode.NIR_UVC && cameraReady) {
                IrPreviewOverlay(
                    frame = irFrame,
                    mirrored = lens == CameraLens.FRONT,
                    externalInput = lens == CameraLens.EXTERNAL,
                    externalAvailable = externalAvailable,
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
            luminance = luminance,
            pwmPoints = pwmPoints,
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
internal fun IrPreviewOverlay(
    frame: IrFrameSnapshot?,
    mirrored: Boolean,
    externalInput: Boolean,
    externalAvailable: Boolean,
    topInset: Dp,
    modifier: Modifier = Modifier,
) {
    if (!externalInput) {
        Box(modifier = modifier.fillMaxSize()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp),
                shape = RoundedCornerShape(8.dp),
                color = Color.Black.copy(alpha = 0.78f),
                border = BorderStroke(1.dp, ReProbeColors.Warning.copy(alpha = 0.6f)),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(
                        text = "IR DETECTION UNAVAILABLE",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.Warning,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Built-in RGB cameras have IR-cut filters and cannot distinguish IR from visible light. Select UVC / EXTERNAL with an IR or thermal camera.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ReProbeColors.TextPrimary,
                    )
                }
            }
        }
        return
    }
    val raster = remember(frame, mirrored) {
        val snapshot = frame ?: return@remember null
        IrRasterizer.render(
            heatmap = snapshot.detection.heatmap,
            rotationDegrees = snapshot.rotationDegrees,
            mirrored = mirrored,
        )
    }
    val rasterBitmap = remember(raster) {
        if (raster == null || raster.width <= 0 || raster.height <= 0) return@remember null
        runCatching {
            Bitmap.createBitmap(
                raster.argb,
                raster.width,
                raster.height,
                Bitmap.Config.ARGB_8888,
            ).asImageBitmap()
        }.getOrNull()
    }
    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize().clipToBounds()) {
            val snapshot = frame ?: return@Canvas
            if (size.width <= 0f || size.height <= 0f) return@Canvas
            val bitmap = rasterBitmap
            if (bitmap != null) {
                drawRect(color = Color.Black.copy(alpha = 0.35f))
                val destination = irImageDestinationRect(
                    imageWidth = snapshot.imageWidth,
                    imageHeight = snapshot.imageHeight,
                    rotationDegrees = snapshot.rotationDegrees,
                    viewWidth = size.width,
                    viewHeight = size.height,
                )
                drawImage(
                    image = bitmap,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(bitmap.width, bitmap.height),
                    dstOffset = IntOffset(
                        destination.left.roundToInt(),
                        destination.top.roundToInt(),
                    ),
                    dstSize = IntSize(
                        destination.width.roundToInt().coerceAtLeast(1),
                        destination.height.roundToInt().coerceAtLeast(1),
                    ),
                    filterQuality = FilterQuality.Low,
                )
            }
            val minHalf = 18.dp.toPx()
            for (hotspot in snapshot.detection.hotspots) {
                val mapped = mapIrHotspotToView(
                    hotspot = hotspot,
                    imageWidth = snapshot.imageWidth,
                    imageHeight = snapshot.imageHeight,
                    rotationDegrees = snapshot.rotationDegrees,
                    mirrored = mirrored,
                    viewWidth = size.width,
                    viewHeight = size.height,
                )
                val cx = mapped.centerX
                val cy = mapped.centerY
                if (cx < -minHalf || cx > size.width + minHalf || cy < -minHalf || cy > size.height + minHalf) {
                    continue
                }
                val halfW = maxOf(mapped.width / 2f, minHalf)
                val halfH = maxOf(mapped.height / 2f, minHalf)
                val left = (cx - halfW).coerceAtLeast(0f)
                val top = (cy - halfH).coerceAtLeast(0f)
                val right = (cx + halfW).coerceAtMost(size.width)
                val bottom = (cy + halfH).coerceAtMost(size.height)
                val rectSize = Size((right - left).coerceAtLeast(0f), (bottom - top).coerceAtLeast(0f))
                if (rectSize.width <= 0f || rectSize.height <= 0f) continue
                drawRect(
                    color = Color.White.copy(alpha = 0.85f),
                    topLeft = Offset(left, top),
                    size = rectSize,
                    style = Stroke(width = 1.5.dp.toPx()),
                )
                val cross = 10.dp.toPx()
                drawLine(
                    color = Color.White.copy(alpha = 0.85f),
                    start = Offset(cx - cross, cy),
                    end = Offset(cx + cross, cy),
                    strokeWidth = 1.5.dp.toPx(),
                )
                drawLine(
                    color = Color.White.copy(alpha = 0.85f),
                    start = Offset(cx, cy - cross),
                    end = Offset(cx, cy + cross),
                    strokeWidth = 1.5.dp.toPx(),
                )
            }
        }
        val detection = frame?.detection
        val hotspotCount = detection?.hotspots?.size
        Surface(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = topInset, start = 8.dp, end = 8.dp),
            shape = RoundedCornerShape(6.dp),
            color = Color.Black.copy(alpha = 0.68f),
            border = BorderStroke(1.dp, ReProbeColors.Border),
        ) {
            Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                Text(
                    text = when (hotspotCount) {
                        null -> "IR HOTSPOTS: SCANNING…"
                        0 -> "IR HOTSPOTS: NONE"
                        else -> "IR HOTSPOTS: $hotspotCount"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hotspotCount != null && hotspotCount > 0) ReProbeColors.Warning else ReProbeColors.TextSecondary,
                )
                Text(
                    text = if (detection != null) {
                        String.format(Locale.US, "LUM %.1f · PEAK %.1f", detection.average, detection.peak)
                    } else {
                        "LUM — · PEAK —"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextSecondary,
                )
                Text(
                    text = "UVC: ${if (externalAvailable) "AVAILABLE" else "NOT EXPOSED"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (externalAvailable) ReProbeColors.Online else ReProbeColors.TextSecondary,
                )
            }
        }
    }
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
    luminance: LuminanceStats,
    pwmPoints: List<Float>,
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

        CameraMode.NIR_UVC -> {
            SectionTitle("NIR / UVC", "UVC IR INPUT")
            Text(
                text = "Select UVC / EXTERNAL with an IR or thermal camera to view it in false color. Built-in RGB cameras have IR-cut filters and are not treated as IR detectors.",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
        }

        CameraMode.PWM_VIEWER -> {
            SectionTitle("PWM / LED VIEWER", "FRAME-RATE LIMITED")
            PwmWaveform(
                points = pwmPoints,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Samples: ${pwmPoints.size} · latest avg ${String.format(Locale.US, "%.1f", luminance.average)} / peak ${String.format(Locale.US, "%.1f", luminance.peak)}",
                style = MaterialTheme.typography.labelSmall,
                color = ReProbeColors.TextSecondary,
            )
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
    onLuminance: (LuminanceStats) -> Unit,
    onIrFrame: (IrFrameSnapshot) -> Unit,
    irExternalInput: Boolean,
    onPwmSample: (Double) -> Unit,
): ImageAnalysis.Analyzer {
    val ocrThrottle = FrameThrottle(300L)
    val luminanceThrottle = FrameThrottle(50L)
    var yBuffer = ByteArray(0)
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

            CameraMode.NIR_UVC, CameraMode.PWM_VIEWER -> {
                if (mode == CameraMode.NIR_UVC && !irExternalInput) {
                    image.close()
                } else {
                    val now = SystemClock.elapsedRealtime()
                    if (!luminanceThrottle.shouldProcess(now)) {
                        image.close()
                    } else {
                        val plane = image.planes.firstOrNull()
                        if (plane != null) {
                            val (nextY, size) = readPlaneBuffer(plane, yBuffer)
                            yBuffer = nextY
                            if (mode == CameraMode.NIR_UVC) {
                                val detection = IrDetector.detectYPlane(
                                    data = yBuffer,
                                    width = image.width,
                                    height = image.height,
                                    rowStride = plane.rowStride,
                                    pixelStride = plane.pixelStride,
                                    dataSize = size,
                                )
                                onIrFrame(
                                    IrFrameSnapshot(
                                        detection = detection,
                                        imageWidth = image.width,
                                        imageHeight = image.height,
                                        rotationDegrees = image.imageInfo.rotationDegrees,
                                    ),
                                )
                            } else {
                                val stats = LuminanceAnalyzer.analyzeYPlane(
                                    data = yBuffer,
                                    width = image.width,
                                    height = image.height,
                                    rowStride = plane.rowStride,
                                    pixelStride = plane.pixelStride,
                                    dataSize = size,
                                )
                                onLuminance(stats)
                                onPwmSample(stats.average)
                            }
                        }
                        image.close()
                    }
                }
            }

            else -> image.close()
        }
    }
}

private fun readPlaneBuffer(
    plane: ImageProxy.PlaneProxy,
    existing: ByteArray,
): Pair<ByteArray, Int> {
    val buffer = plane.buffer.duplicate()
    buffer.rewind()
    val size = buffer.remaining()
    val target = if (existing.size < size) ByteArray(size) else existing
    if (size > 0) buffer.get(target, 0, size)
    return target to size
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
private fun PwmWaveform(points: List<Float>, modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier
            .background(ReProbeColors.Steel, RoundedCornerShape(8.dp))
            .padding(6.dp),
    ) {
        if (points.size < 2) return@Canvas
        val width = size.width
        val height = size.height
        val path = Path()
        points.forEachIndexed { index, value ->
            val x = width * index / (points.size - 1).toFloat()
            val y = height * (1f - value.coerceIn(0f, 1f))
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path = path, color = ReProbeColors.Crimson, style = Stroke(width = 2.5f))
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

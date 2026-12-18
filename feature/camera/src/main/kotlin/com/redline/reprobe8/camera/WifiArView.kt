package com.redline.reprobe8.camera

import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.ar.core.Anchor
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.redline.reprobe8.plugin.theme.ReProbeColors
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.atan2

data class ArPinUi(
    val id: Int,
    val x: Float,
    val y: Float,
    val tracking: Boolean,
    val snapshot: WifiPinSnapshot?,
    val worldX: Float = 0f,
    val worldZ: Float = 0f,
)

data class ArCameraUi(
    val worldX: Float,
    val worldZ: Float,
    val headingRadians: Float,
)

internal data class ArViewUpdate(
    val pins: List<ArPinUi>,
    val camera: ArCameraUi?,
    val walkPath: List<ArWorldPoint>,
    val status: String,
    val error: String?,
)

@Composable
internal fun WifiArView(
    wifiStatus: ConnectedWifiStatus?,
    clearPinsNonce: Int,
    dropPinNonce: Int = 0,
    arTorchEnabled: Boolean = false,
    onSurveyPinsChanged: (List<WifiArSurveyPin>) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var pins by remember { mutableStateOf<List<ArPinUi>>(emptyList()) }
    var cameraUi by remember { mutableStateOf<ArCameraUi?>(null) }
    var walkPath by remember { mutableStateOf<List<ArWorldPoint>>(emptyList()) }
    var statusText by remember { mutableStateOf("STARTING AR…") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val snapshotRef = remember { AtomicReference<WifiPinSnapshot?>(null) }
    SideEffect { snapshotRef.set(wifiStatus?.toPinSnapshot()) }
    val renderer = remember(context) {
        WifiArRenderer(
            context = context,
            snapshotProvider = { snapshotRef.get() },
        ) { update ->
            pins = update.pins
            cameraUi = update.camera
            walkPath = update.walkPath
            statusText = update.status
            errorMessage = update.error
        }
    }
    val glView = remember(context) {
        GLSurfaceView(context).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    renderer.resume()
                    glView.onResume()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    glView.onPause()
                    renderer.pause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            renderer.resume()
            glView.onResume()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            glView.onPause()
            renderer.close()
        }
    }

    LaunchedEffect(clearPinsNonce) {
        if (clearPinsNonce > 0) renderer.clearPins()
    }

    LaunchedEffect(dropPinNonce) {
        if (dropPinNonce > 0) renderer.dropPin()
    }

    LaunchedEffect(arTorchEnabled) {
        renderer.setTorchEnabled(arTorchEnabled)
    }

    val surveyPins = pins.map { pin ->
        WifiArSurveyPin(
            id = pin.id,
            worldX = pin.worldX,
            worldZ = pin.worldZ,
            snapshot = pin.snapshot,
        )
    }
    val currentSurveyCallback by rememberUpdatedState(onSurveyPinsChanged)
    LaunchedEffect(surveyPins) {
        currentSurveyCallback(surveyPins)
    }

    Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { glView },
            modifier = Modifier.fillMaxSize(),
        )
        WifiArPinOverlay(
            pins = pins,
            currentReading = wifiStatus?.toPinSnapshot(),
            statusText = statusText,
            errorMessage = errorMessage,
            camera = cameraUi,
            walkPath = walkPath,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
internal fun WifiArPinOverlay(
    pins: List<ArPinUi>,
    currentReading: WifiPinSnapshot?,
    statusText: String,
    errorMessage: String?,
    camera: ArCameraUi? = null,
    walkPath: List<ArWorldPoint> = emptyList(),
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
    ) {
        val density = LocalDensity.current
        val width = maxWidth
        val height = maxHeight
        val widthPx = with(density) { width.toPx() }
        val heightPx = with(density) { height.toPx() }
        val centerX = widthPx / 2f
        val centerY = heightPx / 2f
        var tappedPinId by remember { mutableStateOf<Int?>(null) }
        var minimapExpanded by rememberSaveable { mutableStateOf(true) }
        val nearestPinId = pins.minByOrNull { pin ->
            val dx = pin.x - centerX
            val dy = pin.y - centerY
            dx * dx + dy * dy
        }?.id
        val focusedPinId = tappedPinId?.takeIf { id -> pins.any { it.id == id } } ?: nearestPinId
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val crosshairColor = currentReading?.let { wifiSignalColor(it.rssi) }
                ?: Color.White.copy(alpha = 0.45f)
            drawCircle(
                color = crosshairColor,
                radius = 22.dp.toPx(),
                center = Offset(cx, cy),
                style = Stroke(width = 1.5.dp.toPx()),
            )
            drawLine(
                color = crosshairColor,
                start = Offset(cx - 30.dp.toPx(), cy),
                end = Offset(cx + 30.dp.toPx(), cy),
                strokeWidth = 1.5.dp.toPx(),
            )
            drawLine(
                color = crosshairColor,
                start = Offset(cx, cy - 30.dp.toPx()),
                end = Offset(cx, cy + 30.dp.toPx()),
                strokeWidth = 1.5.dp.toPx(),
            )
            for (pin in pins) {
                val pinColor = pin.snapshot?.let { wifiSignalColor(it.rssi) } ?: ReProbeColors.TextSecondary
                val stemTop = pin.y - 34.dp.toPx()
                drawLine(
                    color = pinColor,
                    start = Offset(pin.x, pin.y),
                    end = Offset(pin.x, stemTop),
                    strokeWidth = 2.5.dp.toPx(),
                )
                drawCircle(color = pinColor, radius = 7.dp.toPx(), center = Offset(pin.x, stemTop))
                drawCircle(
                    color = Color.Black.copy(alpha = 0.65f),
                    radius = 3.dp.toPx(),
                    center = Offset(pin.x, stemTop),
                )
                drawCircle(
                    color = pinColor.copy(alpha = 0.55f),
                    radius = 5.dp.toPx(),
                    center = Offset(pin.x, pin.y),
                    style = Stroke(width = 1.5.dp.toPx()),
                )
            }
        }

        Surface(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp),
            shape = RoundedCornerShape(5.dp),
            color = Color.Black.copy(alpha = 0.68f),
            border = BorderStroke(1.dp, ReProbeColors.Border),
        ) {
            Text(
                text = "WI-FI AR · $statusText",
                style = MaterialTheme.typography.labelSmall,
                color = if (errorMessage != null) ReProbeColors.Danger else ReProbeColors.TextPrimary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Surface(
                modifier = Modifier.clickable { minimapExpanded = !minimapExpanded },
                shape = RoundedCornerShape(5.dp),
                color = Color.Black.copy(alpha = 0.68f),
                border = BorderStroke(1.dp, ReProbeColors.Border),
            ) {
                Text(
                    text = if (minimapExpanded) "HIDE MAP" else "MAP",
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.TextPrimary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                )
            }
            if (minimapExpanded) {
                Spacer(Modifier.height(4.dp))
                WifiArMinimap(
                    pins = pins,
                    camera = camera,
                    walkPath = walkPath,
                    modifier = Modifier,
                )
            }
        }

        if (errorMessage != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(16.dp),
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.78f),
                border = BorderStroke(1.dp, ReProbeColors.Danger.copy(alpha = 0.6f)),
            ) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = ReProbeColors.Danger,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }

        if (currentReading != null) {
            val currentColor = wifiSignalColor(currentReading.rssi)
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
                shape = RoundedCornerShape(6.dp),
                color = Color.Black.copy(alpha = 0.68f),
                border = BorderStroke(1.dp, currentColor.copy(alpha = 0.8f)),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "HERE · ${currentReading.ssid}",
                        style = MaterialTheme.typography.labelSmall,
                        color = ReProbeColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "RSSI ${currentReading.rssi} dBm · LATENCY ${WifiSignalAr.formatLatency(currentReading.latencyMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = currentColor,
                    )
                }
            }
        }

        pins.forEach { pin ->
            val snapshot = pin.snapshot
            val pinColor = snapshot?.let { wifiSignalColor(it.rssi) } ?: ReProbeColors.TextSecondary
            val anchorX = with(density) { pin.x.toDp() }
            val anchorY = with(density) { pin.y.toDp() }
            if (pin.id != focusedPinId) {
                val pillWidth = 48.dp
                val pillHeight = 22.dp
                val pillX = (anchorX + 10.dp).coerceIn(
                    4.dp,
                    (width - pillWidth - 4.dp).coerceAtLeast(4.dp),
                )
                val pillY = (anchorY - 30.dp).coerceIn(
                    4.dp,
                    (height - pillHeight - 4.dp).coerceAtLeast(4.dp),
                )
                Surface(
                    modifier = Modifier
                        .offset(x = pillX, y = pillY)
                        .width(pillWidth)
                        .clickable { tappedPinId = pin.id },
                    shape = RoundedCornerShape(5.dp),
                    color = Color.Black.copy(alpha = 0.78f),
                    border = BorderStroke(1.dp, pinColor.copy(alpha = 0.85f)),
                ) {
                    Box(
                        modifier = Modifier.height(pillHeight),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = snapshot?.rssi?.toString() ?: "--",
                            style = MaterialTheme.typography.labelSmall,
                            color = pinColor,
                            fontSize = 10.sp,
                        )
                    }
                }
            } else {
                val title = snapshot?.ssid ?: "NO WI-FI SNAPSHOT"
                val rssiLine = snapshot?.let { "RSSI ${it.rssi} dBm" } ?: "RSSI —"
                val latencyLine = snapshot?.let {
                    "LATENCY ${WifiSignalAr.formatLatency(it.latencyMs)}"
                } ?: "LATENCY —"
                val cardHeightReserve = 168.dp
                val cardWidth = 176.dp
                val cardX = (anchorX + 12.dp).coerceIn(
                    4.dp,
                    (width - cardWidth - 4.dp).coerceAtLeast(4.dp),
                )
                val maxCardY = (height - cardHeightReserve).coerceAtLeast(4.dp)
                val cardY = (anchorY - 104.dp).coerceIn(4.dp, maxCardY)
                Surface(
                    modifier = Modifier
                        .offset(x = cardX, y = cardY)
                        .width(cardWidth),
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.76f),
                    border = BorderStroke(1.dp, pinColor.copy(alpha = 0.75f)),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (snapshot != null) {
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = WifiSignalAr.bandLabel(snapshot.frequencyMhz),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.TextSecondary,
                                    fontSize = 9.sp,
                                )
                            }
                        }
                        Text(
                            text = "SNAPSHOT · PIN ${pin.id}",
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextSecondary,
                            fontSize = 9.sp,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = rssiLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = pinColor,
                        )
                        Text(
                            text = latencyLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = ReProbeColors.TextSecondary,
                        )
                        if (snapshot != null) {
                            if (snapshot.wifiStandard != "Unknown" || snapshot.channelWidthMhz > 0) {
                                Text(
                                    text = "${snapshot.wifiStandard} · ${snapshot.channelWidthMhz} MHz",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.TextSecondary,
                                    fontSize = 9.sp,
                                )
                            }
                            if (snapshot.txLinkSpeedMbps > 0 || snapshot.rxLinkSpeedMbps > 0) {
                                Text(
                                    text = "TX ${snapshot.txLinkSpeedMbps} / RX ${snapshot.rxLinkSpeedMbps} Mbps",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.TextSecondary,
                                    fontSize = 9.sp,
                                )
                            }
                            snapshot.rttDistanceMm?.let { distance ->
                                Text(
                                    text = "RTT $distance mm",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.TextSecondary,
                                    fontSize = 9.sp,
                                )
                            }
                            if (snapshot.isRoamPoint) {
                                Text(
                                    text = "BSSID ROAM",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ReProbeColors.Warning,
                                    fontSize = 9.sp,
                                )
                            }
                        }
                        if (!pin.tracking) {
                            Text(
                                text = "PIN TRACKING…",
                                style = MaterialTheme.typography.labelSmall,
                                color = ReProbeColors.Warning,
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun wifiSignalColor(rssi: Int): Color = when (WifiSignalAr.signalLevel(rssi)) {
    3, 4 -> ReProbeColors.Online
    1, 2 -> ReProbeColors.Warning
    else -> ReProbeColors.Danger
}

private class WifiArRenderer(
    private val context: Context,
    private val snapshotProvider: () -> WifiPinSnapshot?,
    private val onUpdate: (ArViewUpdate) -> Unit,
) : GLSurfaceView.Renderer {

    private var initError: String? = null
    private val session: Session? = try {
        Session(context).also { session ->
            val config = Config(session).apply {
                planeFindingMode = Config.PlaneFindingMode.DISABLED
                focusMode = Config.FocusMode.AUTO
                updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                lightEstimationMode = Config.LightEstimationMode.DISABLED
                flashMode = Config.FlashMode.OFF
            }
            session.configure(config)
        }
    } catch (error: Throwable) {
        initError = "ARCore unavailable: ${error.message ?: error::class.simpleName ?: "unknown error"}"
        null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val pins = mutableListOf<TrackedPin>()
    private val walkPath = mutableListOf<ArWorldPoint>()
    private var lastWalkPoint: ArWorldPoint? = null
    private val clearRequested = AtomicBoolean(false)
    private val manualDropRequested = AtomicBoolean(false)
    private val torchEnabled = AtomicBoolean(false)
    private var nextPinId = 1
    private var lastRecordedPinWorld: ArWorldPoint? = null
    private var viewWidth = 0
    private var viewHeight = 0
    private var textureId = 0
    private var program = 0
    private var positionHandle = 0
    private var texCoordHandle = 0
    private var textureUniform = 0
    private val quadCoords = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(quadCoords.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(quadCoords)
            position(0)
        }
    private val texBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private var lastDispatchNanos = 0L
    @Volatile
    private var closed = false

    fun resume() {
        synchronized(lock) {
            if (closed) return
            if (session == null) {
                dispatchArError(initError)
                return
            }
            try {
                session.resume()
            } catch (error: Throwable) {
                dispatchArError("ARCore camera unavailable: ${error.message}")
            }
        }
    }

    fun pause() {
        synchronized(lock) {
            if (closed) return
            try {
                session?.pause()
            } catch (_: Throwable) {
                // Session may already be paused or closed.
            }
        }
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try {
                session?.pause()
            } catch (_: Throwable) {
                // Session may already be paused or closed.
            }
            for (pin in pins) {
                try {
                    pin.anchor.detach()
                } catch (_: Throwable) {
                    // Already gone.
                }
            }
            pins.clear()
            walkPath.clear()
            lastWalkPoint = null
            lastRecordedPinWorld = null
            try {
                session?.close()
            } catch (_: Throwable) {
                // Session may already be closed.
            }
        }
    }

    fun clearPins() {
        clearRequested.set(true)
    }

    fun dropPin() {
        manualDropRequested.set(true)
    }

    fun setTorchEnabled(enabled: Boolean) {
        torchEnabled.set(enabled)
        synchronized(lock) {
            if (closed) return
            val active = session ?: return
            try {
                configureSession(active, torch = enabled)
            } catch (_: Throwable) {
                if (enabled) {
                    try {
                        configureSession(active, torch = false)
                    } catch (_: Throwable) {
                        // Flash mode configuration is best-effort.
                    }
                }
            }
        }
    }

    private fun configureSession(target: Session, torch: Boolean) {
        val config = Config(target).apply {
            planeFindingMode = Config.PlaneFindingMode.DISABLED
            focusMode = Config.FocusMode.AUTO
            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            lightEstimationMode = Config.LightEstimationMode.DISABLED
            flashMode = if (torch) Config.FlashMode.TORCH else Config.FlashMode.OFF
        }
        target.configure(config)
    }

    override fun onSurfaceCreated(gl: javax.microedition.khronos.opengles.GL10?, config: javax.microedition.khronos.egl.EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        try {
            program = createProgram()
            positionHandle = GLES20.glGetAttribLocation(program, "a_Position")
            texCoordHandle = GLES20.glGetAttribLocation(program, "a_TexCoord")
            textureUniform = GLES20.glGetUniformLocation(program, "sTexture")
        } catch (error: Throwable) {
            dispatchArError("AR renderer unavailable: ${error.message}")
            return
        }
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        textureId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER,
            GLES20.GL_LINEAR,
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER,
            GLES20.GL_LINEAR,
        )
        synchronized(lock) {
            if (!closed) {
                try {
                    session?.setCameraTextureName(textureId)
                } catch (_: Throwable) {
                    // Session may have failed to initialize.
                }
            }
        }
    }

    override fun onSurfaceChanged(gl: javax.microedition.khronos.opengles.GL10?, width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
        GLES20.glViewport(0, 0, width, height)
        val rotation = try {
            context.display.rotation
        } catch (_: Throwable) {
            Surface.ROTATION_0
        }
        synchronized(lock) {
            if (!closed) {
                try {
                    session?.setDisplayGeometry(rotation, width, height)
                } catch (_: Throwable) {
                    // Session may have failed to initialize.
                }
            }
        }
    }

    override fun onDrawFrame(gl: javax.microedition.khronos.opengles.GL10?) {
        synchronized(lock) {
            if (closed) return
            val activeSession = session
            if (activeSession == null) {
                dispatchArError(initError)
                return
            }
            val frame = try {
                activeSession.update()
            } catch (error: Throwable) {
                dispatchArError("AR session error: ${error.message}")
                return
            }
            if (frame.timestamp == 0L) return
            drawBackground(frame)

            if (clearRequested.getAndSet(false)) {
                for (pin in pins) {
                    try {
                        pin.anchor.detach()
                    } catch (_: Throwable) {
                        // Already gone.
                    }
                }
                pins.clear()
                walkPath.clear()
                lastWalkPoint = null
                lastRecordedPinWorld = null
            }
            val manualDrop = manualDropRequested.getAndSet(false)
            val cameraWorld = cameraPosePoint(frame)
            if (cameraWorld != null) updateWalkPath(frame, cameraWorld)
            maybeAutoSample(frame, force = manualDrop)

            val projection = FloatArray(16)
            val viewMatrix = FloatArray(16)
            frame.camera.getProjectionMatrix(projection, 0, 0.1f, 100f)
            frame.camera.getViewMatrix(viewMatrix, 0)
            val viewProjection = multiplyMatrices4x4(projection, viewMatrix)
            val projectedPins = projectPins(frame, viewProjection)
            dispatch(
                ArViewUpdate(
                    pins = projectedPins,
                    camera = cameraUi(frame),
                    walkPath = walkPath.toList(),
                    status = statusText(frame),
                    error = null,
                ),
            )
        }
    }

    private fun updateWalkPath(frame: Frame, cameraWorld: ArWorldPoint) {
        if (frame.camera.trackingState != TrackingState.TRACKING) return
        val last = lastWalkPoint
        if (last != null &&
            WifiArPinPolicy.horizontalDistanceMeters(last, cameraWorld) < WALK_POINT_MIN_DISTANCE_METERS
        ) {
            return
        }
        walkPath += cameraWorld
        lastWalkPoint = cameraWorld
        while (walkPath.size > MAX_WALK_POINTS) {
            walkPath.removeAt(0)
        }
    }

    private fun maybeAutoSample(frame: Frame, force: Boolean) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        if (frame.camera.trackingState != TrackingState.TRACKING) return
        val snapshot = snapshotProvider() ?: return
        val phonePose = cameraPosePoint(frame) ?: return
        val candidate = WifiArPinPolicy.pinPlacementFromPhonePose(phonePose)
        if (!force && !WifiArPinPolicy.isDistanceTriggered(lastRecordedPinWorld, candidate)) return
        recordPin(candidate, snapshot)
        lastRecordedPinWorld = candidate
    }

    private fun recordPin(candidate: ArWorldPoint, snapshot: WifiPinSnapshot) {
        val previousBssid = pins.lastOrNull()?.snapshot?.bssid
        val changedFromPrevious = WifiSignalAr.isRoamPoint(previousBssid, snapshot.bssid)
        val mergeIndex = WifiArPinPolicy.nearestPinWithin(
            pins = pins.map { poseTranslation(it.anchor.pose) },
            candidate = candidate,
        )
        if (mergeIndex != null) {
            val existing = pins[mergeIndex].snapshot
            val roam = changedFromPrevious || existing?.isRoamPoint == true
            pins[mergeIndex] = pins[mergeIndex].copy(
                snapshot = snapshot.copy(isRoamPoint = roam),
            )
            return
        }
        val effectiveSnapshot = snapshot.copy(isRoamPoint = changedFromPrevious)
        val anchorPose = try {
            Pose.makeTranslation(candidate.x, candidate.y, candidate.z)
        } catch (_: Throwable) {
            return
        }
        val anchor = try {
            session?.createAnchor(anchorPose)
        } catch (_: Throwable) {
            null
        } ?: return
        while (pins.size >= WifiArPinPolicy.MAX_PINS) {
            val removed = pins.removeAt(0)
            try {
                removed.anchor.detach()
            } catch (_: Throwable) {
                // Already gone.
            }
        }
        pins += TrackedPin(nextPinId++, anchor, effectiveSnapshot)
    }

    private fun cameraPosePoint(frame: Frame): ArWorldPoint? {
        val cameraMatrix = FloatArray(16)
        return try {
            frame.camera.pose.toMatrix(cameraMatrix, 0)
            ArWorldPoint(cameraMatrix[12], cameraMatrix[13], cameraMatrix[14])
        } catch (_: Throwable) {
            null
        }
    }

    private fun cameraUi(frame: Frame): ArCameraUi? {
        val cameraMatrix = FloatArray(16)
        return try {
            frame.camera.pose.toMatrix(cameraMatrix, 0)
            val forwardX = -cameraMatrix[8]
            val forwardZ = -cameraMatrix[10]
            if (!forwardX.isFinite() || !forwardZ.isFinite()) return null
            ArCameraUi(
                worldX = cameraMatrix[12],
                worldZ = cameraMatrix[14],
                headingRadians = atan2(forwardX, forwardZ),
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun poseTranslation(pose: Pose): ArWorldPoint? {
        val matrix = FloatArray(16)
        return try {
            pose.toMatrix(matrix, 0)
            ArWorldPoint(matrix[12], matrix[13], matrix[14])
        } catch (_: Throwable) {
            null
        }
    }

    private fun projectPins(frame: Frame, viewProjection: FloatArray): List<ArPinUi> {
        if (viewWidth <= 0 || viewHeight <= 0) return emptyList()
        val cameraTracking = frame.camera.trackingState
        return pins.mapNotNull { pin ->
            val world = poseTranslation(pin.anchor.pose) ?: return@mapNotNull null
            val projected = projectWorldPoint(
                floatArrayOf(world.x, world.y, world.z),
                viewProjection,
            ) ?: return@mapNotNull null
            if (projected.zNdc < -1f || projected.zNdc > 1f) return@mapNotNull null
            val screenX = (projected.xNdc + 1f) * 0.5f * viewWidth
            val screenY = (1f - (projected.yNdc + 1f) * 0.5f) * viewHeight
            if (screenX < -40f || screenX > viewWidth + 40f || screenY < -40f || screenY > viewHeight + 40f) {
                return@mapNotNull null
            }
            ArPinUi(
                id = pin.id,
                x = screenX,
                y = screenY,
                tracking = cameraTracking == TrackingState.TRACKING &&
                    pin.anchor.trackingState == TrackingState.TRACKING,
                snapshot = pin.snapshot,
                worldX = world.x,
                worldZ = world.z,
            )
        }
    }

    private fun statusText(frame: Frame): String = when {
        frame.camera.trackingState == TrackingState.PAUSED -> "TRACKING PAUSED"
        pins.isNotEmpty() && pins.any { it.anchor.trackingState == TrackingState.TRACKING } ->
            "AUTO PIN EVERY 1 M · ${pins.size} PIN${if (pins.size == 1) "" else "S"}"
        pins.isNotEmpty() -> "PIN TRACKING LOST"
        else -> "AUTO PIN EVERY 1 M · WALK OR DROP PIN"
    }

    private fun dispatchArError(message: String?) {
        dispatch(
            ArViewUpdate(
                pins = emptyList(),
                camera = null,
                walkPath = emptyList(),
                status = "AR ERROR",
                error = message,
            ),
        )
    }

    private fun dispatch(update: ArViewUpdate) {
        if (closed) return
        val now = System.nanoTime()
        if (update.error == null && now - lastDispatchNanos < DISPATCH_INTERVAL_NS) return
        lastDispatchNanos = now
        mainHandler.post {
            if (!closed) onUpdate(update)
        }
    }

    private fun drawBackground(frame: Frame) {
        if (program == 0 || textureId == 0) return
        val texCoords = FloatArray(8)
        try {
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                quadCoords,
                Coordinates2d.TEXTURE_NORMALIZED,
                texCoords,
            )
        } catch (_: Throwable) {
            return
        }
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniform1i(textureUniform, 0)

        texBuffer.position(0)
        texBuffer.put(texCoords)
        texBuffer.position(0)
        quadBuffer.position(0)
        GLES20.glEnableVertexAttribArray(positionHandle)
        GLES20.glVertexAttribPointer(positionHandle, 2, GLES20.GL_FLOAT, false, 0, quadBuffer)
        GLES20.glEnableVertexAttribArray(texCoordHandle)
        GLES20.glVertexAttribPointer(texCoordHandle, 2, GLES20.GL_FLOAT, false, 0, texBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(positionHandle)
        GLES20.glDisableVertexAttribArray(texCoordHandle)
        GLES20.glUseProgram(0)
    }

    private fun createProgram(): Int {
        val vertexShader = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fragmentShader = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IllegalStateException("AR background shader link failed: $log")
        }
        GLES20.glDeleteShader(vertexShader)
        GLES20.glDeleteShader(fragmentShader)
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("AR background shader compile failed: $log")
        }
        return shader
    }

    private data class TrackedPin(
        val id: Int,
        val anchor: Anchor,
        val snapshot: WifiPinSnapshot?,
    )

    private companion object {
        const val WALK_POINT_MIN_DISTANCE_METERS = 0.15f
        const val MAX_WALK_POINTS = 200
        const val DISPATCH_INTERVAL_NS = 33_000_000L

        const val VERTEX_SHADER = """
            attribute vec2 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_TexCoord;
            void main() {
                gl_Position = vec4(a_Position, 0.0, 1.0);
                v_TexCoord = a_TexCoord;
            }
        """

        const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES sTexture;
            varying vec2 v_TexCoord;
            void main() {
                gl_FragColor = texture2D(sTexture, v_TexCoord);
            }
        """
    }
}

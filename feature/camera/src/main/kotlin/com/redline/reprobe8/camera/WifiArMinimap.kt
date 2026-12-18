package com.redline.reprobe8.camera

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.redline.reprobe8.plugin.theme.ReProbeColors
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.cos

data class MinimapPoint(
    val x: Float,
    val y: Float,
)

data class MinimapViewport(
    val centerX: Float,
    val centerZ: Float,
    val rangeMeters: Float,
) {
    fun project(
        worldX: Float,
        worldZ: Float,
        canvasSizePx: Float,
        paddingPx: Float = 0f,
    ): MinimapPoint {
        val half = canvasSizePx / 2f
        val usable = (half - paddingPx).coerceAtLeast(1f)
        val scale = usable / rangeMeters.coerceAtLeast(0.001f)
        return MinimapPoint(
            x = half + (worldX - centerX) * scale,
            y = half + (worldZ - centerZ) * scale,
        )
    }
}

fun computeMinimapViewport(
    pins: List<ArWorldPoint>,
    walkPath: List<ArWorldPoint>,
    camera: ArWorldPoint?,
    minRangeMeters: Float = 2f,
): MinimapViewport {
    val points = buildList {
        addAll(pins)
        addAll(walkPath)
        if (camera != null) add(camera)
    }
    val safeMinRange = minRangeMeters.coerceAtLeast(0.5f)
    if (points.isEmpty()) {
        return MinimapViewport(centerX = 0f, centerZ = 0f, rangeMeters = safeMinRange)
    }
    val minX = points.minOf { it.x }
    val maxX = points.maxOf { it.x }
    val minZ = points.minOf { it.z }
    val maxZ = points.maxOf { it.z }
    val centerX = (minX + maxX) / 2f
    val centerZ = (minZ + maxZ) / 2f
    val maxRadius = points.maxOf { point -> hypot(point.x - centerX, point.z - centerZ) }
    val range = max(maxRadius * 1.25f, safeMinRange)
    return MinimapViewport(centerX = centerX, centerZ = centerZ, rangeMeters = range)
}

@Composable
internal fun WifiArMinimap(
    pins: List<ArPinUi>,
    camera: ArCameraUi?,
    walkPath: List<ArWorldPoint>,
    modifier: Modifier = Modifier,
) {
    val pinPoints = remember(pins) {
        pins.map { pin -> ArWorldPoint(pin.worldX, 0f, pin.worldZ) }
    }
    val cameraPoint = camera?.let { ArWorldPoint(it.worldX, 0f, it.worldZ) }
    val viewport = remember(pinPoints, walkPath, cameraPoint) {
        computeMinimapViewport(pins = pinPoints, walkPath = walkPath, camera = cameraPoint)
    }
    Surface(
        modifier = modifier.size(140.dp),
        shape = RoundedCornerShape(8.dp),
        color = Color.Black.copy(alpha = 0.68f),
        border = BorderStroke(1.dp, ReProbeColors.Border),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp),
        ) {
            val canvasSize = size.minDimension
            val paddingPx = 4.dp.toPx()
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = (canvasSize / 2f - paddingPx).coerceAtLeast(1f)
            drawCircle(
                color = ReProbeColors.Border.copy(alpha = 0.65f),
                radius = radius,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
            drawCircle(
                color = ReProbeColors.Border.copy(alpha = 0.35f),
                radius = radius * 0.5f,
                center = center,
                style = Stroke(width = 1.dp.toPx()),
            )
            drawLine(
                color = ReProbeColors.Border.copy(alpha = 0.25f),
                start = Offset(center.x - radius, center.y),
                end = Offset(center.x + radius, center.y),
                strokeWidth = 1.dp.toPx(),
            )
            drawLine(
                color = ReProbeColors.Border.copy(alpha = 0.25f),
                start = Offset(center.x, center.y - radius),
                end = Offset(center.x, center.y + radius),
                strokeWidth = 1.dp.toPx(),
            )

            if (walkPath.size >= 2) {
                val path = Path()
                walkPath.forEachIndexed { index, point ->
                    val projected = viewport.project(point.x, point.z, canvasSize, paddingPx)
                    if (index == 0) {
                        path.moveTo(projected.x, projected.y)
                    } else {
                        path.lineTo(projected.x, projected.y)
                    }
                }
                drawPath(
                    path = path,
                    color = ReProbeColors.TextSecondary.copy(alpha = 0.7f),
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }

            pins.forEach { pin ->
                val projected = viewport.project(pin.worldX, pin.worldZ, canvasSize, paddingPx)
                val color = pin.snapshot?.let { wifiSignalColor(it.rssi) } ?: ReProbeColors.TextSecondary
                val point = Offset(projected.x, projected.y)
                drawCircle(color = color, radius = 4.dp.toPx(), center = point)
                if (pin.snapshot?.isRoamPoint == true) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.85f),
                        radius = 6.5.dp.toPx(),
                        center = point,
                        style = Stroke(width = 1.2.dp.toPx()),
                    )
                }
            }

            if (camera != null) {
                val projected = viewport.project(camera.worldX, camera.worldZ, canvasSize, paddingPx)
                val centerPoint = Offset(projected.x, projected.y)
                val direction = Offset(
                    x = sin(camera.headingRadians),
                    y = cos(camera.headingRadians),
                )
                val perpendicular = Offset(-direction.y, direction.x)
                val arrowLength = 9.dp.toPx()
                val backOffset = 4.dp.toPx()
                val tip = Offset(
                    centerPoint.x + direction.x * arrowLength,
                    centerPoint.y + direction.y * arrowLength,
                )
                val left = Offset(
                    centerPoint.x - direction.x * backOffset + perpendicular.x * backOffset,
                    centerPoint.y - direction.y * backOffset + perpendicular.y * backOffset,
                )
                val right = Offset(
                    centerPoint.x - direction.x * backOffset - perpendicular.x * backOffset,
                    centerPoint.y - direction.y * backOffset - perpendicular.y * backOffset,
                )
                val arrow = Path().apply {
                    moveTo(tip.x, tip.y)
                    lineTo(left.x, left.y)
                    lineTo(right.x, right.y)
                    close()
                }
                drawPath(arrow, color = Color.White)
                drawCircle(color = Color.White, radius = 2.dp.toPx(), center = centerPoint)
            }
        }
    }
}

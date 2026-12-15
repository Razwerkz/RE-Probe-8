package com.redline.reprobe8.camera

/** Normalized bounds of a detected IR/NIR hotspot in unrotated image space. */
data class IrHotspot(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val centerX: Float,
    val centerY: Float,
    val peak: Double,
    val contrast: Double,
)

data class IrDetection(
    val average: Double,
    val peak: Double,
    val hotspots: List<IrHotspot>,
)

data class IrFrameSnapshot(
    val detection: IrDetection,
    val imageWidth: Int,
    val imageHeight: Int,
    val rotationDegrees: Int,
)

data class IrOverlayRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

/**
 * Finds localized bright emitters in a camera Y plane. Near-IR emitters appear
 * as high-contrast hotspots on phone camera sensors; large uniform bright
 * regions are ignored because they are ambient light rather than a localized
 * emitter.
 */
object IrDetector {
    fun detectYPlane(
        data: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int = 1,
        dataSize: Int = data.size,
        sampleStep: Int = 4,
        minPeak: Double = 180.0,
        minContrast: Double = 45.0,
        maxHotspots: Int = 6,
    ): IrDetection {
        val limit = dataSize.coerceAtMost(data.size)
        if (limit <= 0 || width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0 || maxHotspots <= 0) {
            return IrDetection(0.0, 0.0, emptyList())
        }
        val step = sampleStep.coerceAtLeast(1)
        val cols = (width + step - 1) / step
        val rows = (height + step - 1) / step
        if (cols <= 0 || rows <= 0) return IrDetection(0.0, 0.0, emptyList())

        val grid = DoubleArray(cols * rows)
        var sum = 0.0
        var count = 0L
        var peak = 0
        for (gy in 0 until rows) {
            val rowBase = (gy.toLong() * step) * rowStride
            for (gx in 0 until cols) {
                val index = rowBase + (gx.toLong() * step) * pixelStride
                if (index in 0 until limit.toLong()) {
                    val value = data[index.toInt()].toInt() and 0xFF
                    grid[gy * cols + gx] = value.toDouble()
                    sum += value
                    count += 1
                    if (value > peak) peak = value
                }
            }
        }
        if (count == 0L) return IrDetection(0.0, 0.0, emptyList())
        val average = sum / count
        val threshold = maxOf(minPeak, minOf(235.0, maxOf(average * 1.75, average + minContrast)))
        if (peak < threshold) return IrDetection(average, peak.toDouble(), emptyList())

        val totalCells = cols * rows
        val hot = BooleanArray(totalCells) { grid[it] >= threshold }
        val visited = BooleanArray(totalCells)
        val queue = IntArray(totalCells)
        val components = mutableListOf<Component>()

        for (start in 0 until totalCells) {
            if (!hot[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var minGx = cols
            var maxGx = -1
            var minGy = rows
            var maxGy = -1
            var cellCount = 0
            var componentPeak = 0.0
            var weightSum = 0.0
            var weightedX = 0.0
            var weightedY = 0.0

            while (head < tail) {
                val index = queue[head++]
                val gx = index % cols
                val gy = index / cols
                val value = grid[index]
                cellCount += 1
                if (gx < minGx) minGx = gx
                if (gx > maxGx) maxGx = gx
                if (gy < minGy) minGy = gy
                if (gy > maxGy) maxGy = gy
                if (value > componentPeak) componentPeak = value
                weightSum += value
                weightedX += (gx + 0.5) * value
                weightedY += (gy + 0.5) * value

                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = gx + dx
                        val ny = gy + dy
                        if (nx !in 0 until cols || ny !in 0 until rows) continue
                        val neighbor = ny * cols + nx
                        if (hot[neighbor] && !visited[neighbor]) {
                            visited[neighbor] = true
                            queue[tail++] = neighbor
                        }
                    }
                }
            }

            // A whole bright frame is ambient light, not a localized emitter.
            if (cellCount.toDouble() > totalCells * MAX_COMPONENT_COVERAGE) continue
            if (weightSum <= 0.0) continue
            val left = (minGx * step).toFloat() / width
            val right = ((maxGx + 1) * step).coerceAtMost(width).toFloat() / width
            val top = (minGy * step).toFloat() / height
            val bottom = ((maxGy + 1) * step).coerceAtMost(height).toFloat() / height
            val centerX = ((weightedX / weightSum) * step / width).toFloat().coerceIn(0f, 1f)
            val centerY = ((weightedY / weightSum) * step / height).toFloat().coerceIn(0f, 1f)
            components += Component(
                cellCount = cellCount,
                hotspot = IrHotspot(
                    left = left.coerceIn(0f, 1f),
                    top = top.coerceIn(0f, 1f),
                    right = right.coerceIn(0f, 1f),
                    bottom = bottom.coerceIn(0f, 1f),
                    centerX = centerX,
                    centerY = centerY,
                    peak = componentPeak,
                    contrast = componentPeak - average,
                ),
            )
        }

        components.sortWith(
            compareByDescending<Component> { it.hotspot.peak }
                .thenByDescending { it.cellCount },
        )
        return IrDetection(
            average = average,
            peak = peak.toDouble(),
            hotspots = components.take(maxHotspots).map { it.hotspot },
        )
    }

    private data class Component(
        val cellCount: Int,
        val hotspot: IrHotspot,
    )

    private const val MAX_COMPONENT_COVERAGE = 0.5
}

/**
 * Maps a normalized hotspot from CameraX ImageAnalysis space onto a PreviewView
 * sized [viewWidth] x [viewHeight] with FILL_CENTER scaling.
 */
fun mapIrHotspotToView(
    hotspot: IrHotspot,
    imageWidth: Int,
    imageHeight: Int,
    rotationDegrees: Int,
    mirrored: Boolean,
    viewWidth: Float,
    viewHeight: Float,
): IrOverlayRect {
    if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) {
        return IrOverlayRect(0f, 0f, 0f, 0f)
    }
    val rotation = ((rotationDegrees % 360) + 360) % 360
    val swapped = rotation == 90 || rotation == 270
    val displayAspect = if (swapped) {
        imageHeight.toFloat() / imageWidth.toFloat()
    } else {
        imageWidth.toFloat() / imageHeight.toFloat()
    }
    val viewAspect = viewWidth / viewHeight

    fun mapPoint(x: Float, y: Float): Pair<Float, Float> {
        val (u0, v0) = when (rotation) {
            90 -> (1f - y) to x
            180 -> (1f - x) to (1f - y)
            270 -> y to (1f - x)
            else -> x to y
        }
        val u = if (mirrored) 1f - u0 else u0
        val v = v0
        return if (displayAspect > viewAspect) {
            val displayedWidth = viewHeight * displayAspect
            val offsetX = (viewWidth - displayedWidth) / 2f
            (offsetX + u * displayedWidth) to (v * viewHeight)
        } else {
            val displayedHeight = viewWidth / displayAspect
            val offsetY = (viewHeight - displayedHeight) / 2f
            (u * viewWidth) to (offsetY + v * displayedHeight)
        }
    }

    val corners = listOf(
        mapPoint(hotspot.left, hotspot.top),
        mapPoint(hotspot.right, hotspot.top),
        mapPoint(hotspot.left, hotspot.bottom),
        mapPoint(hotspot.right, hotspot.bottom),
    )
    val minX = corners.minOf { it.first }
    val maxX = corners.maxOf { it.first }
    val minY = corners.minOf { it.second }
    val maxY = corners.maxOf { it.second }
    return IrOverlayRect(minX, minY, maxX, maxY)
}

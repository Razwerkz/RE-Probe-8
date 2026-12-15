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

class IrHeatmap(
    val columns: Int,
    val rows: Int,
    val values: FloatArray,
) {
    fun intensity(column: Int, row: Int): Float {
        if (column !in 0 until columns || row !in 0 until rows) return 0f
        return values[row * columns + column]
    }

    companion object {
        val EMPTY = IrHeatmap(0, 0, FloatArray(0))
    }
}

data class IrDetection(
    val average: Double,
    val peak: Double,
    val hotspots: List<IrHotspot>,
    val heatmap: IrHeatmap = IrHeatmap.EMPTY,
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
        val heatScale = (255.0 - average).coerceAtLeast(1.0)
        val heatValues = FloatArray(cols * rows) { index ->
            ((grid[index] - average) / heatScale).coerceIn(0.0, 1.0).toFloat()
        }
        val heatmap = IrHeatmap(cols, rows, heatValues)
        val threshold = maxOf(minPeak, minOf(235.0, maxOf(average * 1.75, average + minContrast)))
        if (peak < threshold) {
            return IrDetection(average, peak.toDouble(), emptyList(), heatmap)
        }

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
            heatmap = heatmap,
        )
    }

    private data class Component(
        val cellCount: Int,
        val hotspot: IrHotspot,
    )

    private const val MAX_COMPONENT_COVERAGE = 0.5
}

/** False-color palette for making IR/contrast signal visible in the viewfinder. */
object IrPalette {
    fun argb(signal: Float): Int {
        val t = signal.coerceIn(0f, 1f)
        if (t <= BACKGROUND_CUTOFF) return 0
        val alpha = (0.15f + 0.85f * t).coerceIn(0f, 1f)
        val (r, g, b) = when {
            t < 0.35f -> lerpRgb(20f, 40f, 160f, 0f, 220f, 255f, t / 0.35f)
            t < 0.65f -> lerpRgb(0f, 220f, 255f, 255f, 235f, 60f, (t - 0.35f) / 0.30f)
            t < 0.85f -> lerpRgb(255f, 235f, 60f, 255f, 80f, 20f, (t - 0.65f) / 0.20f)
            else -> lerpRgb(255f, 80f, 20f, 255f, 255f, 255f, (t - 0.85f) / 0.15f)
        }
        val a = (alpha * 255f).toInt().coerceIn(0, 255)
        return (a shl 24) or
            (r.toInt().coerceIn(0, 255) shl 16) or
            (g.toInt().coerceIn(0, 255) shl 8) or
            b.toInt().coerceIn(0, 255)
    }

    private fun lerpRgb(
        r0: Float,
        g0: Float,
        b0: Float,
        r1: Float,
        g1: Float,
        b1: Float,
        t: Float,
    ): Triple<Float, Float, Float> {
        val p = t.coerceIn(0f, 1f)
        return Triple(
            r0 + (r1 - r0) * p,
            g0 + (g1 - g0) * p,
            b0 + (b1 - b0) * p,
        )
    }

    private const val BACKGROUND_CUTOFF = 0.04f
}

data class IrRaster(
    val width: Int,
    val height: Int,
    val argb: IntArray,
)

/** Rotates/mirrors a heatmap into display orientation as ARGB pixels for drawing. */
object IrRasterizer {
    fun render(
        heatmap: IrHeatmap,
        rotationDegrees: Int,
        mirrored: Boolean,
    ): IrRaster {
        if (heatmap.columns <= 0 || heatmap.rows <= 0 ||
            heatmap.values.size < heatmap.columns * heatmap.rows
        ) {
            return IrRaster(0, 0, IntArray(0))
        }
        val rotation = ((rotationDegrees % 360) + 360) % 360
        val swapped = rotation == 90 || rotation == 270
        val outCols = if (swapped) heatmap.rows else heatmap.columns
        val outRows = if (swapped) heatmap.columns else heatmap.rows
        val pixels = IntArray(outCols * outRows)

        for (row in 0 until heatmap.rows) {
            for (col in 0 until heatmap.columns) {
                val signal = heatmap.intensity(col, row)
                val color = IrPalette.argb(signal)
                var displayCol = when (rotation) {
                    90 -> heatmap.rows - 1 - row
                    180 -> heatmap.columns - 1 - col
                    270 -> row
                    else -> col
                }
                val displayRow = when (rotation) {
                    90 -> col
                    180 -> heatmap.rows - 1 - row
                    270 -> heatmap.columns - 1 - col
                    else -> row
                }
                if (mirrored) displayCol = outCols - 1 - displayCol
                if (displayCol in 0 until outCols && displayRow in 0 until outRows) {
                    pixels[displayRow * outCols + displayCol] = color
                }
            }
        }
        return IrRaster(outCols, outRows, pixels)
    }
}

/** Destination rectangle for FILL_CENTER preview image covering a view. */
fun irImageDestinationRect(
    imageWidth: Int,
    imageHeight: Int,
    rotationDegrees: Int,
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
    return if (displayAspect > viewAspect) {
        val displayedWidth = viewHeight * displayAspect
        val offsetX = (viewWidth - displayedWidth) / 2f
        IrOverlayRect(offsetX, 0f, offsetX + displayedWidth, viewHeight)
    } else {
        val displayedHeight = viewWidth / displayAspect
        val offsetY = (viewHeight - displayedHeight) / 2f
        IrOverlayRect(0f, offsetY, viewWidth, offsetY + displayedHeight)
    }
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

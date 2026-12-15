package com.redline.reprobe8.camera

import kotlin.math.sqrt

data class ArWorldPoint(
    val x: Float,
    val y: Float,
    val z: Float,
)

object WifiArPinPolicy {
    const val SAMPLE_INTERVAL_SECONDS = 10
    const val SAMPLE_INTERVAL_NANOS = SAMPLE_INTERVAL_SECONDS * 1_000_000_000L
    const val MERGE_RADIUS_METERS = 0.6096f // 2 feet.

    fun isSampleDue(lastSampleNs: Long, nowNs: Long): Boolean =
        lastSampleNs == 0L || nowNs - lastSampleNs >= SAMPLE_INTERVAL_NANOS

    fun distanceMeters(a: ArWorldPoint, b: ArWorldPoint): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun nearestPinWithin(
        pins: List<ArWorldPoint?>,
        candidate: ArWorldPoint,
        radiusMeters: Float = MERGE_RADIUS_METERS,
    ): Int? = pins.indices
        .asSequence()
        .mapNotNull { index ->
            val pin = pins[index] ?: return@mapNotNull null
            index to distanceMeters(pin, candidate)
        }
        .filter { (_, distance) -> distance <= radiusMeters }
        .minByOrNull { (_, distance) -> distance }
        ?.first
}

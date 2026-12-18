package com.redline.reprobe8.camera

import kotlin.math.sqrt

data class ArWorldPoint(
    val x: Float,
    val y: Float,
    val z: Float,
)

object WifiArPinPolicy {
    const val DISTANCE_TRIGGER_METERS = 1.0f
    const val MERGE_RADIUS_METERS = 0.6096f // 2 feet.
    const val MAX_PINS = 40
    const val PHONE_POSE_OFFSET_Y = -0.35f

    fun isDistanceTriggered(
        lastRecordedPin: ArWorldPoint?,
        currentPose: ArWorldPoint,
    ): Boolean = lastRecordedPin == null ||
        horizontalDistanceMeters(lastRecordedPin, currentPose) >= DISTANCE_TRIGGER_METERS

    fun pinPlacementFromPhonePose(pose: ArWorldPoint): ArWorldPoint = ArWorldPoint(
        x = pose.x,
        y = pose.y + PHONE_POSE_OFFSET_Y,
        z = pose.z,
    )

    fun distanceMeters(a: ArWorldPoint, b: ArWorldPoint): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun horizontalDistanceMeters(a: ArWorldPoint, b: ArWorldPoint): Float {
        val dx = a.x - b.x
        val dz = a.z - b.z
        return sqrt(dx * dx + dz * dz)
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

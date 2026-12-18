package com.redline.reprobe8.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiArPinPolicyTest {

    @Test
    fun `first pose triggers a pin and subsequent pins require one meter walked`() {
        val origin = ArWorldPoint(0f, 0f, 0f)
        assertTrue(WifiArPinPolicy.isDistanceTriggered(lastRecordedPin = null, currentPose = origin))
        assertFalse(
            WifiArPinPolicy.isDistanceTriggered(
                lastRecordedPin = origin,
                currentPose = ArWorldPoint(0.99f, 0f, 0f),
            ),
        )
        assertTrue(
            WifiArPinPolicy.isDistanceTriggered(
                lastRecordedPin = origin,
                currentPose = ArWorldPoint(1.0f, 0f, 0f),
            ),
        )
        assertTrue(
            WifiArPinPolicy.isDistanceTriggered(
                lastRecordedPin = origin,
                currentPose = ArWorldPoint(0f, 0f, -1.1f),
            ),
        )
        assertFalse(
            WifiArPinPolicy.isDistanceTriggered(
                lastRecordedPin = origin,
                currentPose = ArWorldPoint(0f, 0.8f, 0.2f),
            ),
        )
    }

    @Test
    fun `pin placement uses phone pose with a downward offset`() {
        assertEquals(
            ArWorldPoint(x = 1.2f, y = 1.15f, z = -2.3f),
            WifiArPinPolicy.pinPlacementFromPhonePose(ArWorldPoint(1.2f, 1.5f, -2.3f)),
        )
        assertEquals(40, WifiArPinPolicy.MAX_PINS)
        assertEquals(1.0f, WifiArPinPolicy.DISTANCE_TRIGGER_METERS, 0.0001f)
        assertEquals(-0.35f, WifiArPinPolicy.PHONE_POSE_OFFSET_Y, 0.0001f)
    }

    @Test
    fun `measures three dimensional distance in meters`() {
        val origin = ArWorldPoint(0f, 0f, 0f)
        assertEquals(1f, WifiArPinPolicy.distanceMeters(origin, ArWorldPoint(1f, 0f, 0f)), 0.0001f)
        assertEquals(1f, WifiArPinPolicy.distanceMeters(origin, ArWorldPoint(0f, 1f, 0f)), 0.0001f)
        assertEquals(1f, WifiArPinPolicy.distanceMeters(origin, ArWorldPoint(0f, 0f, 1f)), 0.0001f)
        assertEquals(0.6096f, WifiArPinPolicy.MERGE_RADIUS_METERS, 0.0001f)
    }

    @Test
    fun `merges into the nearest pin within two feet only`() {
        val candidate = ArWorldPoint(0f, 0f, 0f)
        val pins = listOf(
            ArWorldPoint(0.6f, 0f, 0f),
            ArWorldPoint(0.5f, 0f, 0f),
            ArWorldPoint(2f, 0f, 0f),
            null,
        )
        assertEquals(1, WifiArPinPolicy.nearestPinWithin(pins, candidate))
        assertNull(WifiArPinPolicy.nearestPinWithin(listOf(ArWorldPoint(0.61f, 0f, 0f)), candidate))
        assertNull(WifiArPinPolicy.nearestPinWithin(listOf(null, ArWorldPoint(5f, 0f, 0f)), candidate))
        assertNull(WifiArPinPolicy.nearestPinWithin(emptyList(), candidate))
    }

    @Test
    fun `updates a pin instead of adding when exactly at merge radius`() {
        val candidate = ArWorldPoint(0f, 0f, 0f)
        val pins = listOf(ArWorldPoint(WifiArPinPolicy.MERGE_RADIUS_METERS, 0f, 0f))
        assertEquals(0, WifiArPinPolicy.nearestPinWithin(pins, candidate))
        val justOutside = listOf(ArWorldPoint(WifiArPinPolicy.MERGE_RADIUS_METERS + 0.001f, 0f, 0f))
        assertNull(WifiArPinPolicy.nearestPinWithin(justOutside, candidate))
    }
}

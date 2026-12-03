package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class DirectionTest {
    @Test fun relativeWrapsAroundNorth() {
        assertEquals(20f, Direction.relative(10f, 350f), 0.01f)
        assertEquals(-20f, Direction.relative(350f, 10f), 0.01f)
        assertEquals(-180f, Direction.relative(180f, 0f), 0.01f)
    }

    @Test fun turnTextSaysAheadInsideCone() {
        assertEquals("앞쪽이에요", Direction.turnText(25f))
        assertEquals("오른쪽으로 약 90°", Direction.turnText(88f))
        assertEquals("왼쪽으로 약 50°", Direction.turnText(-46f))
        assertEquals("뒤쪽이에요", Direction.turnText(170f))
    }

    @Test fun displayedDistanceIsRounded() {
        assertEquals("약 25m", Direction.distanceText(23.4f))
        assertEquals("약 5m", Direction.distanceText(1.2f))
        assertEquals("약 130m", Direction.distanceText(127f))
    }

    @Test fun guidanceRequiresTwoValidAccuraciesAndEnoughSeparation() {
        assertEquals(20f, Direction.combinedAccuracy(8f, 12f)!!, 0f)
        assertNull(Direction.combinedAccuracy(null, 5f))
        assertNull(Direction.combinedAccuracy(5f, null))
        assertNull(Direction.combinedAccuracy(-1f, 5f))
        assertNull(Direction.combinedAccuracy(5f, Float.NaN))
        assertTrue(Direction.directionReliable(100f, 60f))
        assertFalse(Direction.directionReliable(99.99f, 60f))
        assertFalse(Direction.directionReliable(200f, 60.01f))
        assertFalse(Direction.directionReliable(0f, 0f))
        assertFalse(Direction.directionReliable(100f, null))
        assertFalse(Direction.directionReliable(100f, Float.POSITIVE_INFINITY))
    }

    @Test fun distanceCanBeShownWithoutDirection() {
        assertTrue(Direction.distanceReliable(70f, 55f))
        assertFalse(Direction.directionReliable(70f, 55f))
        assertTrue(Direction.distanceReliable(120f, 100f))
        assertFalse(Direction.directionReliable(120f, 100f))
        assertFalse(Direction.distanceReliable(120f, 100.01f))
        assertFalse(Direction.distanceReliable(120f, null))
        assertFalse(Direction.distanceReliable(0f, 1f))
        assertFalse(Direction.distanceReliable(Float.NaN, 1f))
    }

    @Test fun proximityCueGetsLouderAndLevelsOffWithinLocationError() {
        val distant = Direction.proximityVolume(100f, 3f)
        val approaching = Direction.proximityVolume(30f, 3f)
        val nearby = Direction.proximityVolume(5f, 3f)
        assertTrue(distant < approaching && approaching < nearby)
        assertEquals(0.12f, distant, 0.001f)
        assertEquals(0.75f, nearby, 0.001f)
        assertEquals(approaching, Direction.proximityVolume(5f, 30f), 0.001f)
    }

    @Test fun acceptedResponderCanReadDistanceAndTurnTowardTheIncident() {
        val accuracy = Direction.combinedAccuracy(4f, 5f)
        assertTrue(Direction.directionReliable(30f, accuracy))
        assertEquals("약 30m", Direction.distanceText(30f))
        assertEquals("오른쪽으로 약 90°", Direction.turnText(Direction.relative(180f, 90f)))
    }

    @Test fun offsetPlacesPreviewTargetAtGivenDistanceAndBearing() {
        val (lat, lng) = Direction.offset(37.5665, 126.9780, 45.0, 25.0)
        // 같은 계산식(구면)으로 되돌려 거리·방향을 확인한다.
        val dLat = Math.toRadians(lat - 37.5665); val dLng = Math.toRadians(lng - 126.9780)
        val north = dLat * 6_371_000; val east = dLng * 6_371_000 * Math.cos(Math.toRadians(37.5665))
        assertEquals(25.0, Math.hypot(north, east), 0.2)
        assertEquals(45.0, Math.toDegrees(Math.atan2(east, north)), 0.5)
    }

    @Test fun previewTargetStaysBeyondLocationError() {
        assertEquals(25.0, Direction.previewMeters(null), 0.0)
        assertEquals(60.0, Direction.previewMeters(20f), 0.0)
        assertEquals(150.0, Direction.previewMeters(500f), 0.0)
        assertTrue(Direction.directionReliable(Direction.previewMeters(20f).toFloat(), 20f))
    }

    @Test fun frameHoldsBothPointsAndKeepsTargetWhereItHappened() {
        val target = 37.5665 to 126.9780
        val me = Direction.offset(target.first, target.second, 225.0, 80.0) // 동료에서 남서쪽 80m
        val frame = Direction.frameFor(listOf(target, me))
        assertTrue(frame.holds(target.first, target.second))
        assertTrue(frame.holds(me.first, me.second))
        // 빨강은 틀 가운데가 아니라 북동쪽에 있다.
        val (e, n) = frame.local(target.first, target.second)
        assertTrue(e > 10 && n > 10)
        // 걸어서 동료 쪽으로 가도 틀은 그대로이고, 내 점만 다가간다.
        val closer = Direction.offset(target.first, target.second, 225.0, 20.0)
        assertTrue(frame.holds(closer.first, closer.second))
        val (ce, cn) = frame.local(closer.first, closer.second)
        assertEquals(20.0, Math.hypot(e - ce, n - cn), 0.5)
    }

    @Test fun frameHasMinimumSize() {
        assertEquals(30.0, Direction.frameFor(listOf(37.5 to 127.0)).halfSpanM, 0.0)
    }

    @Test fun smoothingCrossesNorthTheShortWay() {
        val s = Direction.smooth(350f, 10f, keep = 0.5f)
        assertEquals(0f, if (s > 180) s - 360 else s, 0.01f)
        assertEquals(90f, Direction.smooth(null, 450f), 0.01f)
    }
}

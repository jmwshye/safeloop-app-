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

    @Test fun distanceIsRoundedAndHonestAboutError() {
        assertEquals("약 25m", Direction.distanceText(23.4f, 8f))
        assertEquals("약 5m", Direction.distanceText(1.2f, null))
        assertEquals("약 130m", Direction.distanceText(127f, 10f))
        assertEquals("가까이 있어요", Direction.distanceText(12f, 20f))
        assertFalse(Direction.directionReliable(12f, 20f))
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
        assertEquals(80.0, Direction.previewMeters(40f), 0.0)
        assertEquals(150.0, Direction.previewMeters(500f), 0.0)
        assertTrue(Direction.directionReliable(Direction.previewMeters(40f).toFloat(), 40f))
    }

    @Test fun smoothingCrossesNorthTheShortWay() {
        val s = Direction.smooth(350f, 10f, keep = 0.5f)
        assertEquals(0f, if (s > 180) s - 360 else s, 0.01f)
        assertEquals(90f, Direction.smooth(null, 450f), 0.01f)
    }
}

package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class DirectionTest {
    @Test fun gridIsSkippedWhenThePointsAreFarApart() {
        // 현장 안(반폭 100m, 판 반폭 150px): 50m 칸이 75px라 그린다.
        assertTrue(gridVisible(50f, 150f / 100f))
        // GPS가 엉뚱한 곳(반폭 4,400km)을 잡으면 200m 칸이 1픽셀도 안 돼 그리지 않는다. 그리면 화면이 멈췄다.
        assertFalse(gridVisible(200f, 150f / 4_400_000f))
    }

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

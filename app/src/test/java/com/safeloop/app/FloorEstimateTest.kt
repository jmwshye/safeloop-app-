package com.safeloop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloorEstimateTest {
    private val hour = 3_600_000L
    private fun hpaFor(m: Double) = m / FloorEstimate.HPA_M

    @Test fun weatherChangeCancelsBetweenTwoPhonesReadAtTheSameMoment() {
        // 작업 전 모임(같은 높이)에서 두 폰이 기준값을 맞춤. 기종 차이로 사고 폰이 1.2hPa 높게 읽음.
        val victimBase = FloorEstimate.Baseline(1011.2, 0)
        val meBase = FloorEstimate.Baseline(1010.0, 0)
        // 2시간 뒤 날씨로 기압이 1hPa 내려감(약 8m). 사고 폰은 12m 위에 있음.
        val meNow = 1010.0 - 1.0
        val victimNow = 1011.2 - 1.0 - hpaFor(12.0)
        val h = FloorEstimate.aboveMe(victimBase, victimNow, meBase, meNow, 2 * hour)!!
        assertEquals(12.0, h.centerM, 0.01)
        assertEquals(4.0, h.errorM, 0.01) // 두 폰 순간 오차 2m + 기압계 흐름 0.5m/시간 × 2대 × 2시간
        assertEquals("약 8~16m 위", FloorEstimate.diffLabel(h))
    }

    @Test fun floorIsAddedInParenthesesOnlyWhenTheSiteEnteredFloorHeight() {
        val h = FloorEstimate.Height(12.0, 4.0)
        // 층 높이를 모르면 높이만. 앱이 임의의 층 높이로 층을 말하지 않는다.
        assertEquals("약 8~16m 위", FloorEstimate.diffLabel(h, null))
        // 관리자가 이 동의 층 높이를 3m로 입력했으면 괄호로 예상 층을 붙인다.
        assertEquals("약 8~16m 위 (약 3~5층 위)", FloorEstimate.diffLabel(h, 3.0))
        // 층 높이가 4m인 현장은 같은 높이라도 층이 달라진다.
        assertEquals("약 8~16m 위 (약 2~4층 위)", FloorEstimate.diffLabel(h, 4.0))
        // 층 범위가 넓으면(2.5m 층, 3~6층) 층은 빼고 높이만.
        assertEquals("약 8~16m 위", FloorEstimate.diffLabel(h, 2.5))
        // 잘못된 층 높이는 무시한다.
        assertEquals("약 8~16m 위", FloorEstimate.diffLabel(h, 0.0))
    }

    @Test fun baselinesTakenAtDifferentTimesAddWeatherError() {
        val same = FloorEstimate.aboveMe(FloorEstimate.Baseline(1010.0, 0), 1009.0, FloorEstimate.Baseline(1010.0, 0), 1009.0, hour)!!
        val apart = FloorEstimate.aboveMe(FloorEstimate.Baseline(1010.0, 0), 1009.0, FloorEstimate.Baseline(1010.0, hour), 1009.0, hour)!!
        assertEquals(3.0, same.errorM, 0.01) // 순간 2m + 흐름 0.5m × 1시간 × 2대
        assertEquals(5.0, apart.errorM, 0.01) // 순간 2m + 날씨 2.5m × 1시간 + 흐름 0.5m × 1시간(먼저 맞춘 폰만)
    }

    @Test fun singlePhoneEstimateWidensWithTimeAndStopsGivingHeight() {
        val base = FloorEstimate.Baseline(1010.0, 0)
        val soon = FloorEstimate.aboveBaseline(base, 1010.0 - hpaFor(7.5), hour / 2)!!
        assertEquals("출근 위치보다 약 5~10m 위", FloorEstimate.label(soon))
        assertEquals("출근 위치보다 약 5~10m 위 (약 2~4층)", FloorEstimate.label(soon, 3.0))
        // 3시간 뒤에는 날씨 변화가 지워지지 않아 범위가 너무 넓다. 높이도 층도 말하지 않는다.
        val late = FloorEstimate.aboveBaseline(base, 1010.0 - hpaFor(7.5), 3 * hour)!!
        assertNull(FloorEstimate.label(late))
        assertNull(FloorEstimate.label(late, 3.0))
    }

    @Test fun heightLabels() {
        assertEquals("같은 높이 근처(위아래 약 1m)", FloorEstimate.diffLabel(FloorEstimate.Height(0.0, 1.0)))
        assertEquals("약 2~6m 아래", FloorEstimate.diffLabel(FloorEstimate.Height(-4.0, 2.0)))
        assertEquals("같은 높이 근처(위아래 약 4m)", FloorEstimate.diffLabel(FloorEstimate.Height(1.0, 3.0)))
        assertEquals("출근 위치보다 약 3~5m 아래", FloorEstimate.label(FloorEstimate.Height(-4.0, 0.5)))
        assertNull("폭 16m는 넓어서 말하지 않음", FloorEstimate.diffLabel(FloorEstimate.Height(9.0, 8.0)))
    }

    @Test fun floorLabels() {
        assertEquals("3층", FloorEstimate.floorLabel(FloorEstimate.Height(7.5, 1.0), 3.0))
        assertEquals("지하 1층", FloorEstimate.floorLabel(FloorEstimate.Height(-2.0, 1.0), 3.0))
        assertEquals("지하 1층~2층", FloorEstimate.floorLabel(FloorEstimate.Height(1.0, 2.0), 3.0))
        assertNull(FloorEstimate.floorLabel(FloorEstimate.Height(10.0, 6.0), 3.0))
        assertEquals("같은 층 근처", FloorEstimate.floorDiffLabel(FloorEstimate.Height(0.0, 1.0), 3.0))
        assertEquals("약 1~2층 아래", FloorEstimate.floorDiffLabel(FloorEstimate.Height(-4.5, 1.0), 3.0))
        assertEquals("같은 층이거나 1층 위", FloorEstimate.floorDiffLabel(FloorEstimate.Height(2.0, 1.0), 3.0))
        assertEquals("같은 층 근처(위아래 1층 오차)", FloorEstimate.floorDiffLabel(FloorEstimate.Height(0.0, 3.5), 3.0))
    }

    @Test fun badReadingsGiveNothing() {
        val base = FloorEstimate.Baseline(1010.0, 0)
        assertNull(FloorEstimate.aboveMe(base, Double.NaN, base, 1010.0, 0))
        assertNull(FloorEstimate.aboveBaseline(base, 0.0, 0))
        assertNotNull(FloorEstimate.aboveBaseline(base, 1009.0, 0))
        assertTrue(FloorEstimate.aboveBaseline(base, 1009.0, 0)!!.centerM > 8)
    }
}

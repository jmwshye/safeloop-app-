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
        // 2시간 뒤 날씨로 기압이 1hPa 내려감(약 8m). 사고 폰은 12m(4층 높이) 위에 있음.
        val meNow = 1010.0 - 1.0
        val victimNow = 1011.2 - 1.0 - hpaFor(12.0)
        val h = FloorEstimate.aboveMe(victimBase, victimNow, meBase, meNow, 2 * hour)!!
        assertEquals(12.0, h.centerM, 0.01)
        assertEquals(4.0, h.errorM, 0.01) // 두 폰 순간 오차 2m + 기압계 흐름 0.5m/시간 × 2대 × 2시간
        assertEquals("약 3~5층 위", FloorEstimate.diffLabel(h))
    }

    @Test fun baselinesTakenAtDifferentTimesAddWeatherError() {
        val same = FloorEstimate.aboveMe(FloorEstimate.Baseline(1010.0, 0), 1009.0, FloorEstimate.Baseline(1010.0, 0), 1009.0, hour)!!
        val apart = FloorEstimate.aboveMe(FloorEstimate.Baseline(1010.0, 0), 1009.0, FloorEstimate.Baseline(1010.0, hour), 1009.0, hour)!!
        assertEquals(3.0, same.errorM, 0.01) // 순간 2m + 흐름 0.5m × 1시간 × 2대
        assertEquals(5.0, apart.errorM, 0.01) // 순간 2m + 날씨 2.5m × 1시간 + 흐름 0.5m × 1시간(먼저 맞춘 폰만)
    }

    @Test fun singlePhoneEstimateWidensWithTimeAndStopsNamingFloors() {
        val base = FloorEstimate.Baseline(1010.0, 0)
        val soon = FloorEstimate.aboveBaseline(base, 1010.0 - hpaFor(7.5), hour / 2)!!
        assertEquals("2~4층", FloorEstimate.floorLabel(soon))
        // 3시간 뒤에는 날씨 변화가 지워지지 않아 범위가 너무 넓다. 층을 말하지 않는다.
        val late = FloorEstimate.aboveBaseline(base, 1010.0 - hpaFor(7.5), 3 * hour)!!
        assertNull(FloorEstimate.floorLabel(late))
    }

    @Test fun floorLabels() {
        assertEquals("3층", FloorEstimate.floorLabel(FloorEstimate.Height(7.5, 1.0)))
        assertEquals("지하 1층", FloorEstimate.floorLabel(FloorEstimate.Height(-2.0, 1.0)))
        assertEquals("지하 1층~2층", FloorEstimate.floorLabel(FloorEstimate.Height(1.0, 2.0)))
        assertNull(FloorEstimate.floorLabel(FloorEstimate.Height(10.0, 6.0)))
    }

    @Test fun diffLabels() {
        assertEquals("같은 층 근처", FloorEstimate.diffLabel(FloorEstimate.Height(0.0, 1.0)))
        assertEquals("약 1~2층 아래", FloorEstimate.diffLabel(FloorEstimate.Height(-4.5, 1.0)))
        assertEquals("같은 층이거나 1층 위", FloorEstimate.diffLabel(FloorEstimate.Height(2.0, 1.0)))
        assertEquals("같은 층 근처(위아래 1층 오차)", FloorEstimate.diffLabel(FloorEstimate.Height(0.0, 3.5)))
        assertNull(FloorEstimate.diffLabel(FloorEstimate.Height(9.0, 8.0)))
    }

    @Test fun badReadingsGiveNothing() {
        val base = FloorEstimate.Baseline(1010.0, 0)
        assertNull(FloorEstimate.aboveMe(base, Double.NaN, base, 1010.0, 0))
        assertNull(FloorEstimate.aboveBaseline(base, 0.0, 0))
        assertNotNull(FloorEstimate.aboveBaseline(base, 1009.0, 0))
        assertTrue(FloorEstimate.aboveBaseline(base, 1009.0, 0)!!.centerM > 8)
    }
}

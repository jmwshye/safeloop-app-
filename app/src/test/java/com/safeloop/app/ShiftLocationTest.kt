package com.safeloop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ShiftLocationTest {
    private fun fix(at: Long, latitude: Double = 37.0) = LocationFix(latitude, 127.0, 5.0, at)

    @Test fun sendsEachMeasurementOnce() {
        val box = LocationOutbox()
        assertNull(box.next())
        box.offer(fix(1_000))
        val first = box.next()
        assertEquals(fix(1_000), first)
        box.sent(first!!)
        // 새 측정이 없으면 같은 좌표를 다시 보내지 않는다.
        assertNull(box.next())
        box.offer(fix(6_000, 37.0001))
        assertEquals(fix(6_000, 37.0001), box.next())
    }

    @Test fun failedUploadIsRetriedWithNewestMeasurement() {
        val box = LocationOutbox()
        box.offer(fix(1_000))
        box.next()
        box.offer(fix(3_000, 37.0002))
        assertEquals(fix(3_000, 37.0002), box.next())
    }

    @Test fun ignoresOlderOrInvalidMeasurements() {
        val box = LocationOutbox()
        box.offer(fix(5_000))
        box.offer(fix(4_000, 38.0))
        box.offer(LocationFix(91.0, 127.0, 5.0, 9_000))
        box.offer(LocationFix(37.0, 127.0, Double.NaN, 9_000))
        assertEquals(fix(5_000), box.latest)
        assertFalse(LocationFix(37.0, 181.0, 5.0, 0).valid)
    }

    @Test fun incidentUsesOnlyRecentMeasurementAndKeepsMeasuredTime() {
        val box = LocationOutbox()
        box.offer(fix(1_700_000_000_000))
        assertEquals("2023-11-14T22:13:20Z", box.recent(1_700_000_005_000)!!.body()["capturedAt"])
        assertNull(box.recent(1_700_000_000_000 + 120_001))
    }

    @Test fun sendIntervalIsLimitedToExperimentValues() {
        assertEquals(listOf(5, 10, 30, 10, 10), listOf(5, 10, 30, 0, 15).map(::locationSendSeconds))
    }
}

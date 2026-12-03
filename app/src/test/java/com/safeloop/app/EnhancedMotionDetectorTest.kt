package com.safeloop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnhancedMotionDetectorTest {
    @Test fun normalModeAcceptsTwoGWithLateStillness() {
        val detector = MotionDetector(enhancedNormalMode = true)
        assertFalse(detector.sample(1_000, 21.0, 0.0, 0.0))
        assertEquals(4_000L, (1_020L..4_000L step 20).first { detector.sample(it, 0.0, 0.0, 0.0) })
    }

    @Test fun stillnessInFirstHalfAloneIsInsufficient() {
        val detector = MotionDetector(enhancedNormalMode = true)
        detector.sample(1_000, 32.0, 0.0, 0.0)
        assertFalse((1_020L..4_000L step 20).any {
            detector.sample(it, if (it <= 2_500) 0.0 else 4.0, 0.0, 0.0)
        })
    }

    @Test fun sustainedTiltSupportsBothStrongAndWeakImpacts() {
        fun reason(impact: Double, movingUntil: Long): String? {
            val detector = MotionDetector(enhancedNormalMode = true)
            val alerts = (0L..4_000L step 20).filter { time ->
                if (time < 1_000) detector.recordRaw(time, 0.0, 0.0, 9.81)
                else detector.recordRaw(time, 9.81, 0.0, 0.0)
                val magnitude = when {
                    time == 1_000L -> impact
                    time in 1_020L..movingUntil -> 4.0
                    else -> 0.0
                }
                detector.sample(time, magnitude, 0.0, 0.0)
            }
            assertEquals(listOf(4_000L), alerts)
            return detector.lastWindow?.substringAfter("reason=")
        }
        assertEquals("posture", reason(21.0, 2_740))
        assertEquals("weak_impact", reason(16.0, 1_000))
    }

    @Test fun lowAccelerationRequiresMeasuredSpanAndKeepsTheSharedCooldown() {
        fun replay(rawTimes: LongProgression): List<Long> {
            val detector = MotionDetector(enhancedNormalMode = true)
            for (at in rawTimes) detector.recordRaw(at, 0.0, 0.0, 4.9)
            return (1_000L..10_000L step 20).filter { time ->
                val magnitude = when (time) {
                    1_000L -> 12.0
                    1_200L -> 16.0
                    5_000L -> 32.0
                    else -> 0.0
                }
                detector.sample(time, magnitude, 0.0, 0.0)
            }
        }
        assertEquals(listOf(4_000L), replay(860L..920L step 20))
        assertEquals(listOf(8_000L), replay(800L..920L step 120))
    }

    @Test fun incompleteObservationCannotTriggerTheLowAccelerationPath() {
        val detector = MotionDetector(enhancedNormalMode = true)
        for (time in 860L..920L step 20) detector.recordRaw(time, 0.0, 0.0, 4.9)
        detector.sample(1_000, 16.0, 0.0, 0.0)
        assertFalse((2_500L..5_500L step 20).any { detector.sample(it, 0.0, 0.0, 0.0) })
    }

    @Test fun highRiskModeStillUsesItsOriginalThreshold() {
        val detector = MotionDetector(enhancedNormalMode = true)
        detector.sample(1_000, 22.0, 0.0, 0.0, highRisk = true)
        assertFalse((1_020L..4_000L step 20).any { detector.sample(it, 0.0, 0.0, 0.0, highRisk = true) })
        detector.sample(5_000, 26.0, 0.0, 0.0, highRisk = true)
        assertTrue((5_020L..8_000L step 20).any { detector.sample(it, 0.0, 0.0, 0.0, highRisk = true) })
    }
}

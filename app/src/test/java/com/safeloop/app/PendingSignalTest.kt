package com.safeloop.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PendingSignalTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("safeloop", Context.MODE_PRIVATE)

    @Test fun unsentSignalOfThisShiftIsFoundSoNextImpactRealerts() {
        assertNull(pendingSignalFor(prefs, "session-1", "site-1"))
        prefs.edit().putString("pendingSignal", """{"requestId":"req-1","siteId":"site-1"}""").putString("signalSession", "session-1")
            .putString("signalSite", "site-1").putString("signalAttendance", "shift-1").putString("attendanceId", "shift-1").commit()
        // 이 근무의 못 보낸 신호가 있으면 새 충격을 버리지 않고 그 신호로 다시 울린다(U7).
        assertEquals("req-1", pendingSignalFor(prefs, "session-1", "site-1"))
        // 다른 로그인·현장·근무의 신호면 새 신호를 따로 만든다.
        assertNull(pendingSignalFor(prefs, "session-2", "site-1"))
        assertNull(pendingSignalFor(prefs, "session-1", "site-2"))
        prefs.edit().putString("attendanceId", "shift-2").commit()
        assertNull(pendingSignalFor(prefs, "session-1", "site-1"))
    }

    @Test fun serviceRetriesSoonThenEveryThirtySecondsForHalfAnHour() {
        // WorkManager가 멈춘 망에서도 서비스가 직접 다시 보낸다. 처음엔 빨리, 그 뒤 30초마다.
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 30_000L, 30_000L), (0..4).map(SignalRetry::delayMs))
        val tries = generateSequence(0) { it + 1 }.runningFold(0L) { sum, i -> sum + SignalRetry.delayMs(i) }.takeWhile { it < SignalRetry.WINDOW_MS }.count() - 1
        assertTrue("30분 동안 50번 넘게 시도: $tries", tries > 50)
    }
}

package com.safeloop.app

import android.content.Intent
import android.os.Binder
import android.os.Looper
import android.os.SystemClock

/** In-process debug input for preview or the authenticated loopback integration fixture. */
class MotionReplayService : SafetyService() {
    companion object {
        const val LOCAL_TEST_URL = "http://127.0.0.1:43122"
    }

    private val repository by lazy { Repository(this) }
    private fun replayEnabled(): Boolean {
        if (repository.prefs.getBoolean("previewMonitoring", false)) return true
        return repository.serverUrl == LOCAL_TEST_URL &&
            repository.currentUser?.email?.endsWith("@motion.test") == true
    }

    // The binder supplies every sample in this service, including quiet intervals.
    override fun startMotionInput() = replayEnabled()

    override fun onBind(intent: Intent?) = if (replayEnabled()) Input() else null

    inner class Input : Binder() {
        fun sample(measuredAtMs: Long, x: Double, y: Double, z: Double) {
            check(Looper.myLooper() == Looper.getMainLooper()) { "Replay samples must use the service main thread" }
            check(replayEnabled()) { "Replay requires preview or the local integration fixture" }
            processLinearAcceleration(measuredAtMs, doubleArrayOf(x, y, z), SystemClock.elapsedRealtime())
        }
    }
}

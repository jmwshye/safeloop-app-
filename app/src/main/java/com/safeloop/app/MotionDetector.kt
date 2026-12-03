package com.safeloop.app

import kotlin.math.sqrt

/** Estimates a fall from linear acceleration, with raw acceleration as optional evidence. */
class MotionDetector(private val enhancedNormalMode: Boolean = false) {
    companion object {
        const val WATCH_MS = 3_000L
        const val MIN_OBSERVED_MS = 2_000L
        const val COOLDOWN_MS = 20_000L
        const val ANSWER_GAP_MS = 5_000L

        private const val G = 9.81
        private const val STILL_ACCELERATION = 1.5
        private const val MAX_SAMPLE_GAP_MS = 1_000L
        private const val LATE_START_MS = 1_500L
        private const val MIN_LATE_OBSERVED_MS = 1_000L
        private const val LOW_CANDIDATE_INTERVAL_MS = 400L
        private const val LOW_LOOKBACK_MS = 700L
        private const val LOW_MAX_GAP_MS = 100L
        private const val RAW_HISTORY_MS = 5_000L
    }

    private class Window(val start: Long, initialMagnitude: Double) {
        var peak = initialMagnitude
        var earlyPeak = initialMagnitude
        var observed = 0L
        var still = 0L
        var lateObserved = 0L
        var lateStill = 0L

        fun add(at: Long, previous: Long, magnitude: Double) {
            peak = maxOf(peak, magnitude)
            if (at - start <= LOW_CANDIDATE_INTERVAL_MS) earlyPeak = maxOf(earlyPeak, magnitude)
            val dt = (at - previous).coerceAtMost(200)
            val lateDt = (at - maxOf(previous, start + LATE_START_MS)).coerceIn(0, dt)
            observed += dt
            lateObserved += lateDt
            if (magnitude < STILL_ACCELERATION) {
                still += dt
                lateStill += lateDt
            }
        }

        fun hasStillness(ratio: Double) = observed >= MIN_OBSERVED_MS && still.toDouble() / observed >= ratio
        fun passesLateCheck() = lateObserved < MIN_LATE_OBSERVED_MS || lateStill.toDouble() / lateObserved >= 0.65
    }

    private var strong: Window? = null
    private var weak: Window? = null
    private val lowCandidates = ArrayDeque<Window>()
    private var lastLowCandidateAt: Long? = null
    private val rawSamples = ArrayDeque<PostureConfirmation.Sample>()
    private var lastAt: Long? = null
    private var lastEnhanced: Boolean? = null
    private var cooldownUntil = Long.MIN_VALUE

    var lastDetectedPeakG = 0.0
        private set
    var lastImpactAt = 0L
        private set
    var lastWindow: String? = null
        private set
    val tracking get() = strong != null || weak != null || lowCandidates.isNotEmpty()

    fun answeredSafe() {
        val last = lastAt ?: return
        cooldownUntil = minOf(cooldownUntil, last + ANSWER_GAP_MS)
    }

    fun recordRaw(at: Long, x: Double, y: Double, z: Double) {
        if (!enhancedNormalMode || !x.isFinite() || !y.isFinite() || !z.isFinite()) return
        if (rawSamples.lastOrNull()?.let { it.atMs >= at } == true) return
        rawSamples.addLast(PostureConfirmation.Sample(at, doubleArrayOf(x, y, z)))
        while (rawSamples.first().atMs < at - RAW_HISTORY_MS || rawSamples.size > 1_500) {
            rawSamples.removeFirst()
        }
    }

    fun sample(at: Long, x: Double, y: Double, z: Double, highRisk: Boolean = false): Boolean {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return false
        val previous = lastAt
        if (previous != null && at <= previous) return false
        lastAt = at
        val enhanced = enhancedNormalMode && !highRisk
        if (lastEnhanced != enhanced || previous != null && at - previous > MAX_SAMPLE_GAP_MS) clearCandidates()
        lastEnhanced = enhanced
        if (at < cooldownUntil) return false

        val magnitude = sqrt(x * x + y * y + z * z)
        val impactThreshold = G * when {
            enhanced -> 2.0
            highRisk -> 2.5
            else -> 3.0
        }
        val activeStrong = strong
        val completedStrong = if (activeStrong == null) {
            if (magnitude >= impactThreshold) strong = Window(at, magnitude)
            null
        } else {
            activeStrong.add(at, checkNotNull(previous), magnitude)
            activeStrong.takeIf { at - it.start >= WATCH_MS }?.also { strong = null }
        }

        if (!enhanced) {
            val completed = completedStrong ?: return false
            val reason = if (completed.hasStillness(0.7)) "stillness" else null
            return finish(completed, at, reason)
        }
        if (completedStrong != null && completedStrong.observed >= MIN_OBSERVED_MS && completedStrong.passesLateCheck()) {
            if (completedStrong.hasStillness(0.5)) return finish(completedStrong, at, "stillness")
            if (PostureConfirmation.changed(rawSamples, completedStrong.start)) return finish(completedStrong, at, "posture")
        }
        val completedWeak = observeWeak(at, previous, magnitude, activeStrong != null || strong != null)
        if (completedWeak != null && completedWeak.hasStillness(0.5) && completedWeak.passesLateCheck() &&
            PostureConfirmation.changed(rawSamples, completedWeak.start)
        ) {
            return finish(completedWeak, at, "weak_impact")
        }
        val lowAlert = observeLowCandidates(at, previous, magnitude)
        if (lowAlert != null) return finish(lowAlert, at, "low_acceleration")
        return completedStrong?.let { finish(it, at, null) } ?: false
    }

    private fun observeWeak(at: Long, previous: Long?, magnitude: Double, strongTracking: Boolean): Window? {
        if (strongTracking || magnitude >= 2.0 * G) {
            weak = null
            return null
        }
        val active = weak
        if (active == null) {
            if (magnitude >= 1.5 * G) weak = Window(at, magnitude)
            return null
        }
        active.add(at, checkNotNull(previous), magnitude)
        return active.takeIf { at - it.start >= WATCH_MS }?.also { weak = null }
    }

    private fun observeLowCandidates(at: Long, previous: Long?, magnitude: Double): Window? {
        for (candidate in lowCandidates) candidate.add(at, checkNotNull(previous), magnitude)
        while (lowCandidates.firstOrNull()?.let { at - it.start >= WATCH_MS } == true) {
            val candidate = lowCandidates.removeFirst()
            if (candidate.earlyPeak >= 1.5 * G && candidate.hasStillness(0.35) &&
                candidate.lateObserved >= MIN_LATE_OBSERVED_MS &&
                candidate.lateStill.toDouble() / candidate.lateObserved >= 0.45 &&
                hasLowAccelerationBefore(candidate.start)
            ) return candidate
        }
        if (magnitude >= 1.2 * G && lastLowCandidateAt?.let { at - it < LOW_CANDIDATE_INTERVAL_MS } != true) {
            lowCandidates.addLast(Window(at, magnitude))
            lastLowCandidateAt = at
        }
        return null
    }

    private fun hasLowAccelerationBefore(impact: Long): Boolean {
        var start: Long? = null
        var previous = 0L
        for (sample in rawSamples) {
            if (sample.atMs < impact - LOW_LOOKBACK_MS) continue
            if (sample.atMs >= impact) break
            if (sample.axes.sumOf { it * it } >= (0.75 * G) * (0.75 * G)) {
                start = null
                continue
            }
            if (start == null || sample.atMs - previous > LOW_MAX_GAP_MS) start = sample.atMs
            previous = sample.atMs
            if (sample.atMs - start >= 60) return true
        }
        return false
    }

    private fun finish(window: Window, at: Long, reason: String?): Boolean {
        lastImpactAt = window.start
        lastWindow = "window observed=${window.observed}ms still=${window.still}ms " +
            "peak=%.1fG detected=%b".format(java.util.Locale.ROOT, window.peak / 9.80665, reason != null) +
            (reason?.let { " reason=$it" } ?: "")
        if (reason == null) return false
        lastDetectedPeakG = window.peak / 9.80665
        cooldownUntil = at + COOLDOWN_MS
        clearCandidates()
        return true
    }

    private fun clearCandidates() {
        strong = null
        weak = null
        lowCandidates.clear()
        lastLowCandidateAt = null
    }
}

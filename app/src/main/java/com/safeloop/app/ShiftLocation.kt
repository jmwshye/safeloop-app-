package com.safeloop.app

import java.time.Instant

/** 폰이 측정한 위치 한 건. capturedAtMs는 서버 전송 시각이 아니라 측정 시각이다. */
data class LocationFix(val latitude: Double, val longitude: Double, val accuracyMeters: Double, val capturedAtMs: Long) {
    val valid: Boolean
        get() = latitude.isFinite() && longitude.isFinite() && accuracyMeters.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0 && accuracyMeters in 0.0..100000.0

    fun body(): Map<String, Any> = mapOf(
        "latitude" to latitude, "longitude" to longitude, "accuracyMeters" to accuracyMeters,
        "capturedAt" to Instant.ofEpochMilli(capturedAtMs).toString(),
    )
}

/** 측정 간격과 서버 전송 간격을 분리한다. 최신 측정값 하나만 들고 있다가 전송 주기에 맞춰 내보낸다. */
class LocationOutbox {
    @Volatile
    var latest: LocationFix? = null
        private set
    private var sentCapturedAt = Long.MIN_VALUE

    @Synchronized
    fun offer(fix: LocationFix) {
        if (fix.valid && fix.capturedAtMs > (latest?.capturedAtMs ?: Long.MIN_VALUE)) latest = fix
    }

    /** 이미 보낸 측정값은 다시 보내지 않는다. 같은 좌표를 새 위치처럼 보이게 하지 않기 위해서다. */
    @Synchronized
    fun next(): LocationFix? = latest?.takeIf { it.capturedAtMs > sentCapturedAt }

    @Synchronized
    fun sent(fix: LocationFix) {
        sentCapturedAt = maxOf(sentCapturedAt, fix.capturedAtMs)
    }

    /** 사건 전송에 함께 넣을 좌표. 거리 선정에 쓸 만큼 최신인지는 서버가 측정 시각으로 판단한다. */
    fun recent(nowMs: Long, maxAgeMs: Long = 120_000): LocationFix? = latest?.takeIf { nowMs - it.capturedAtMs in -10_000..maxAgeMs }
}

const val DEFAULT_LOCATION_SEND_SECONDS = 10

/** 비교 실험 대상인 5·10·30초만 허용한다. */
fun locationSendSeconds(value: Int) = if (value == 5 || value == 10 || value == 30) value else DEFAULT_LOCATION_SEND_SECONDS

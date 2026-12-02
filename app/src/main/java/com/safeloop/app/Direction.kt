package com.safeloop.app

import kotlin.math.*

/** 3-5 방향 화면의 계산. 안드로이드 코드가 없어 단위 테스트에서 그대로 쓴다. 각도는 북쪽 0°, 시계 방향. */
object Direction {
    /** 내가 보는 방향 부채꼴의 폭 */
    const val CONE_DEG = 60f
    private const val EARTH_M = 6_371_000.0

    /** -180~180. 양수면 오른쪽 */
    fun relative(bearingToTarget: Float, heading: Float): Float = (((bearingToTarget - heading) % 360 + 540) % 360) - 180

    /** 부채꼴 안에 있으면 앞쪽 */
    fun ahead(relative: Float) = abs(relative) <= CONE_DEG / 2

    /** 걷는 사람이 바로 알아듣게 짧게 말한다. 길 안내가 아니라 방향만 */
    fun turnText(relative: Float): String {
        val a = abs(relative).roundToInt()
        return when {
            ahead(relative) -> "앞쪽이에요"
            a >= 150 -> "뒤쪽이에요"
            relative > 0 -> "오른쪽으로 약 ${roundTo(a, 10)}°"
            else -> "왼쪽으로 약 ${roundTo(a, 10)}°"
        }
    }

    /** 거리는 정확한 척하지 않는다. 오차가 거리보다 크면 방향을 믿지 말라고 한다. */
    fun distanceText(meters: Float, accuracyMeters: Float?): String = when {
        accuracyMeters != null && accuracyMeters >= meters -> "가까이 있어요"
        meters < 100 -> "약 ${roundTo(meters.roundToInt(), 5).coerceAtLeast(5)}m"
        else -> "약 ${roundTo(meters.roundToInt(), 10)}m"
    }

    fun directionReliable(meters: Float, accuracyMeters: Float?) = accuracyMeters == null || accuracyMeters < meters

    /** 체험 모드의 가상 동료 거리. 위치 오차보다 충분히 멀어야 방향이 보인다. */
    fun previewMeters(accuracyMeters: Float?): Double = max(25.0, (accuracyMeters ?: 0f) * 2.0).coerceAtMost(150.0)

    /** 체험 모드: 내 위치에서 bearing 방향으로 meters 떨어진 가상 위치 */
    fun offset(latitude: Double, longitude: Double, bearingDeg: Double, meters: Double): Pair<Double, Double> {
        val lat = Math.toRadians(latitude); val lng = Math.toRadians(longitude)
        val b = Math.toRadians(bearingDeg); val d = meters / EARTH_M
        val lat2 = asin(sin(lat) * cos(d) + cos(lat) * sin(d) * cos(b))
        val lng2 = lng + atan2(sin(b) * sin(d) * cos(lat), cos(d) - sin(lat) * sin(lat2))
        return Math.toDegrees(lat2) to Math.toDegrees(lng2)
    }

    /** 나침반 값을 부드럽게 한다. 359°→1°를 한 바퀴 도는 것으로 보지 않게 각도 차이로 섞는다. */
    fun smooth(previous: Float?, next: Float, keep: Float = 0.8f): Float {
        if (previous == null) return (next % 360 + 360) % 360
        val diff = relative(next, previous)
        return ((previous + diff * (1 - keep)) % 360 + 360) % 360
    }

    private fun roundTo(value: Int, step: Int) = ((value + step / 2) / step) * step
}

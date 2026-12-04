package com.safeloop.app

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 기압으로 층을 범위로 추정한다. 설계와 오차 근거는 docs/설계-층-추정.md.
 *
 * 폰 기압계는 기종마다 절대값이 수 hPa(수십 m) 어긋나고, 날씨로 시간당 0.1~1hPa씩 바뀐다. 그래서 두 가지만 쓴다.
 * - 기준값: 모두가 같은 높이에 있을 때(출근, 작업 전 모임, 점심 복귀) 이 폰이 읽은 기압. 기종 차이를 없앤다.
 * - 같은 순간의 두 폰 비교: 사고 폰과 찾아가는 폰을 같은 순간 비교하면 날씨 변화가 서로 지워진다.
 * 결과는 항상 시스템 추정이고, 범위가 너무 넓으면 층을 말하지 않는다.
 */
object FloorEstimate {
    /** 1hPa ≈ 8.3m (지상 근처) */
    const val HPA_M = HPA_METERS
    /** 아파트·사무동 골조의 한 층 높이 기본값. 동마다 다르면 관리자가 정한다. */
    const val FLOOR_M = 3.0
    /**
     * 두 폰을 같은 순간 비교할 때의 흔들림·반응 늦음 오차(m). 처음엔 1m로 잡았으나, 공개 데이터(두 폰을 같이 들고 다닌 기록,
     * PressureDatasetEval 2장)에서 오차 95%가 1.6m, 승강기 중 1.7m였고 1m 범위는 정답을 78%만 담았다. 그래서 2m.
     */
    const val PAIR_SENSOR_M = 2.0
    /** 한 폰을 기준값과 비교할 때의 순간 오차(m). 공개 데이터에서 계단으로 오르내린 7곳이 모두 이 범위 안이었다. 관리자 웹 floorBoard.ts와 같은 값. */
    const val SINGLE_SENSOR_M = 0.5
    /** 날씨로 바뀌는 기압(시간당 약 0.3hPa)을 높이로 바꾼 값(m/시간). 기준값을 맞춘 시각이 서로 다를 때만 더한다. */
    const val WEATHER_M_PER_H = 2.5
    /** 기준값을 맞춘 뒤 기압계 자체가 흘러가는 양(m/시간) */
    const val DRIFT_M_PER_H = 0.5
    /** 범위가 이만큼(층 수)보다 넓으면 층을 말하지 않는다. "3~5층"까지만 말한다. */
    const val MAX_SPAN_FLOORS = 2

    /** 모두가 같은 높이에 있을 때 읽은 기압. at: ms */
    data class Baseline(val hpa: Double, val at: Long)

    /** 높이 추정(m). 가운데 값과 ± 오차 */
    data class Height(val centerM: Double, val errorM: Double) {
        val fromM get() = centerM - errorM
        val toM get() = centerM + errorM
    }

    private fun hours(ms: Long) = abs(ms) / 3_600_000.0

    /**
     * 사고 폰이 내 폰보다 얼마나 위에 있는지(m, 양수면 위). 두 폰의 지금 기압은 몇 초 안에 읽은 값이어야 한다.
     * 같은 순간 비교라 기준값 이후의 날씨 변화는 지워진다. 기준값을 맞춘 시각이 다르면 그 사이 날씨 변화만큼 오차를 더한다.
     */
    fun aboveMe(target: Baseline, targetNowHpa: Double, me: Baseline, meNowHpa: Double, now: Long): Height? {
        if (listOf(target.hpa, targetNowHpa, me.hpa, meNowHpa).any { !it.isFinite() || it < 300 || it > 1100 }) return null
        val center = ((meNowHpa - targetNowHpa) - (me.hpa - target.hpa)) * HPA_M
        val error = PAIR_SENSOR_M + WEATHER_M_PER_H * hours(target.at - me.at) +
            DRIFT_M_PER_H * (hours(now - target.at) + hours(now - me.at))
        return Height(center, error)
    }

    /**
     * 기준값을 맞춘 곳(1층 바닥 근처라고 둔다)에서 얼마나 위에 있는지(m). 날씨 변화가 지워지지 않으므로
     * 기준값을 맞춘 뒤 시간이 지날수록 오차가 커진다. 관리자 현황판처럼 비교할 폰이 없을 때만 쓴다.
     */
    fun aboveBaseline(base: Baseline, nowHpa: Double, now: Long, baseHeightM: Double = 0.0): Height? {
        if (!base.hpa.isFinite() || !nowHpa.isFinite() || nowHpa < 300 || nowHpa > 1100) return null
        val h = hours(now - base.at)
        return Height((base.hpa - nowHpa) * HPA_M + baseHeightM, SINGLE_SENSOR_M + (WEATHER_M_PER_H + DRIFT_M_PER_H) * h)
    }

    /** 층 번호 범위. 1층 바닥이 0m. 0 아래는 지하(-1 = 지하 1층). 범위가 넓으면 null */
    fun floors(h: Height, floorM: Double = FLOOR_M): IntRange? {
        fun floorOf(m: Double): Int { val i = floor(m / floorM).toInt(); return if (i >= 0) i + 1 else i }
        val r = floorOf(h.fromM)..floorOf(h.toM)
        val span = r.last - r.first - (if (r.first < 0 && r.last > 0) 1 else 0)
        return r.takeIf { span <= MAX_SPAN_FLOORS }
    }

    /** 층 차이 범위(양수면 위). 범위가 넓으면 null */
    fun floorDiff(h: Height, floorM: Double = FLOOR_M): IntRange? {
        val r = (h.fromM / floorM).roundToInt()..(h.toM / floorM).roundToInt()
        return r.takeIf { r.last - r.first <= MAX_SPAN_FLOORS }
    }

    /** 예: "3~4층", "지하 1층~1층", "5층". 범위가 넓으면 null */
    fun floorLabel(h: Height, floorM: Double = FLOOR_M): String? = floors(h, floorM)?.let { r ->
        val one = { f: Int -> com.safeloop.app.floorLabel(f) }
        if (r.first == r.last) one(r.first) else "${one(r.first)}~${one(r.last)}".replace(Regex("^(\\d+)층~"), "$1~")
    }

    /**
     * 찾아가는 동료에게 보이는 한 줄. 범위가 넓으면 null.
     * 예: "약 3~4층 위", "약 1층 아래", "같은 층 근처", "같은 층이거나 1층 위"
     */
    fun diffLabel(h: Height, floorM: Double = FLOOR_M): String? = floorDiff(h, floorM)?.let { r ->
        when {
            r.first >= 1 -> "약 ${span(r.first, r.last)}층 위"
            r.last <= -1 -> "약 ${span(-r.last, -r.first)}층 아래"
            r.first == 0 && r.last == 0 -> "같은 층 근처"
            r.first == 0 -> "같은 층이거나 ${span(1, r.last)}층 위"
            r.last == 0 -> "같은 층이거나 ${span(1, -r.first)}층 아래"
            else -> "같은 층 근처(위아래 1층 오차)"
        }
    }

    private fun span(a: Int, b: Int) = if (a == b) "$a" else "$a~$b"
}

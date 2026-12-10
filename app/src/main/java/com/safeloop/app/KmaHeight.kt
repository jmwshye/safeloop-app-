package com.safeloop.app

/**
 * 서버 `GET /incidents/{id}/height`의 `height`를 찾아가는 동료 화면(3-4, 3-5)의 한 줄로 바꾼다.
 * 기준은 사고 난 사람이 출근한 곳이다(서버 basis=check_in). "1층 바닥"이나 "나보다"라고 쓰지 않는다.
 * 숫자는 항상 범위이고 1m 단위로 바깥쪽으로 맞춘다. 범위가 넓으면 숫자를 말하지 않는다(docs/설계-층-추정.md 3장·7장).
 * 결과가 없거나 계산할 수 없으면 null: 줄을 보이지 않는다.
 */
internal fun kmaHeightLine(height: Map<String, Any?>): String? {
    val status = height["status"] as? String ?: return null
    if (status == "too_wide") return "높이는 알 수 없어요"
    if (status != "ok" && status != "low_accuracy") return null
    val center = (height["centerM"] as? Number)?.toDouble() ?: return null
    val error = (height["errorM"] as? Number)?.toDouble() ?: return null
    val range = FloorEstimate.heightDiffLabel(FloorEstimate.Height(center, error)) ?: return "높이는 알 수 없어요"
    return "출근한 곳보다 $range" + if (status == "low_accuracy") " · 정확도 낮음" else ""
}

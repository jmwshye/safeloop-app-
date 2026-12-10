package com.safeloop.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KmaHeightTest {
    @Test fun responderLineIsARangeFromTheCheckInPlace() {
        // 서버 범위를 1m 단위로 바깥쪽으로 맞춰 "출근한 곳보다"로 말한다. "1층 바닥"이라고 하지 않는다.
        assertEquals("출근한 곳보다 약 8~13m 위", kmaHeightLine(mapOf("status" to "ok", "centerM" to 10.44, "errorM" to 1.88)))
        assertEquals("출근한 곳보다 약 1m 아래~3m 위 · 정확도 낮음", kmaHeightLine(mapOf("status" to "low_accuracy", "centerM" to 0.8, "errorM" to 1.7)))
        assertEquals("출근한 곳보다 약 3~6m 아래", kmaHeightLine(mapOf("status" to "ok", "centerM" to -4.5, "errorM" to 1.2)))
    }

    @Test fun noNumberWhenTheServerCannotSay() {
        assertEquals("높이는 알 수 없어요", kmaHeightLine(mapOf("status" to "too_wide", "centerM" to null, "errorM" to null)))
        assertEquals("높이는 알 수 없어요", kmaHeightLine(mapOf("status" to "ok", "centerM" to 10.0, "errorM" to 7.0)))
        // 결과가 없거나(기상청 꺼 둠·기압계 없음) 계산 못 하면 줄을 보이지 않는다.
        assertNull(kmaHeightLine(emptyMap()))
        assertNull(kmaHeightLine(mapOf("status" to "unavailable")))
        assertNull(kmaHeightLine(mapOf("status" to "ok")))
    }
}

package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

/** 사용자가 고른 U10·U15·U22 결정 중 화면 없이 확인할 수 있는 규칙. U8은 PR #38의 본인 확인을 따른다. */
class UxDecisionTest {
    @Test fun ownPhoneRemindsEveryThirtySecondsDuringPeerStage() {
        // 감지 0초, 본인 확인 15초, 동료 호출 시작. 서버 사건의 deadline은 다음 호출 시각이라 기준으로 쓰지 않는다.
        val call = WorkerCall("c", subject = "worker-1", stage = "peer", createdAt = 1_000L, deadline = 999_999L)
        fun due(now: Long, last: Long? = null, c: WorkerCall = call) = peerReminderDue(c, "worker-1", now, last)
        // 동료 호출 30초 뒤(감지 45초 뒤)에 처음 울리고, 그 뒤 30초마다 울린다(U10).
        assertFalse(due(1_000L + 44_999L))
        assertTrue(due(1_000L + 45_000L))
        assertFalse(due(1_000L + 60_000L, last = 46_000L))
        assertTrue(due(1_000L + 75_000L, last = 46_000L))
        // 본인이 답했거나, 동료가 도착했거나, 사건이 끝났으면 울리지 않는다.
        assertFalse(due(100_000L, c = call.copy(workerResponse = "okay")))
        assertFalse(due(100_000L, c = call.copy(workerResponse = "help_needed")))
        assertFalse(due(100_000L, c = call.copy(arrivedAt = 50_000L)))
        assertFalse(due(100_000L, c = call.copy(status = "closed")))
        // 동료가 수락하고 오는 중이면 계속 울린다. 내가 대상이 아닌 호출이나 본인 확인 단계는 울리지 않는다.
        assertTrue(due(100_000L, c = call.copy(acceptedBy = "buddy", status = "accepted")))
        assertFalse(peerReminderDue(call, "buddy", 100_000L, null))
        assertFalse(due(100_000L, c = call.copy(stage = "self")))
    }
}

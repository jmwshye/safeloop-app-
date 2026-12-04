package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

/** 중간·낮음 UX 문제(U13~U31) 중 화면 없이 확인할 수 있는 규칙. */
class UxFixTest {
    private val peer = CallRecipient("me", "가짜 동료", "buddy", "sent")

    @Test fun declineIsNotACallFailure() {
        val call = WorkerCall("c", subject = "worker", stage = "peer", recipients = listOf(peer))
        assertTrue(call.canAnswer("me", preview = false))
        // 거절하면 수락·거절을 다시 누를 수 없고, 거절했다는 것이 남는다(U13).
        val declined = call.copy(recipients = listOf(peer.copy(declinedAt = 5L)))
        assertTrue(declined.declinedBy("me"))
        assertFalse(declined.canAnswer("me", preview = false))
        // 초대 목록에 없으면 연결 모드에서는 누를 수 없다. 체험 모드는 목록 없이 누를 수 있다.
        assertFalse(call.canAnswer("other", preview = false))
        assertTrue(WorkerCall("p", subject = "preview-buddy", stage = "peer").canAnswer("preview-self", preview = true))
        // 체험 모드 거절도 서버처럼 내 거절 시각을 남긴다. 호출 실패(수락자 없음)로 바꾸지 않는다.
        val local = WorkerCall("p", subject = "preview-buddy", stage = "peer").declineLocally("preview-self", "김민수", 9L)
        assertTrue(local.declinedBy("preview-self"))
        assertFalse(local.canAnswer("preview-self", preview = true))
        assertEquals("", local.serverStatus)
    }
}

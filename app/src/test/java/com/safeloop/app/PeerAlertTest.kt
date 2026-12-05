package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class PeerAlertTest {
    @Test fun remembersEachCallOnce() {
        val first = rememberAlerted(null, "a")
        assertEquals("a", first)
        // 푸시로 이미 알린 호출을 폴링이 다시 울리지 않는다.
        assertNull(rememberAlerted(first, "a"))
        assertEquals("a,b", rememberAlerted(first, "b"))
        // 오래된 것부터 버린다.
        assertEquals("b,c", rememberAlerted("a,b", "c", keep = 2))
    }

    @Test fun alertsOnlyInvitedCallsNobodyAccepted() {
        val me = CallRecipient("me", "가짜 동료", "buddy", "sent")
        val call = WorkerCall("c", subject = "worker", subjectName = "가짜 작업자", stage = "peer", recipients = listOf(me))
        assertEquals(listOf("c"), callsToAlert(listOf(call), "me").map { it.id })
        // 초대받지 않았거나, 내 호출이거나, 다른 동료가 수락했거나, 거절했거나, 끝난 호출은 울리지 않는다.
        assertTrue(callsToAlert(listOf(call), "other").isEmpty())
        assertTrue(callsToAlert(listOf(call), "worker").isEmpty())
        assertTrue(callsToAlert(listOf(call.accept("other")), "me").isEmpty())
        assertTrue(callsToAlert(listOf(call.copy(recipients = listOf(me.copy(declinedAt = 1L)))), "me").isEmpty())
        assertTrue(callsToAlert(listOf(call.copy(status = "closed")), "me").isEmpty())
    }

    @Test fun clearsAlertsNoLongerWaitingForMe() {
        // 알린 a·b 가운데 b만 아직 내 응답을 기다린다 → a 알림을 지운다.
        assertEquals(listOf("a"), staleAlerts("a,b", setOf("b")))
        assertTrue(staleAlerts(null, emptySet()).isEmpty())
    }
}

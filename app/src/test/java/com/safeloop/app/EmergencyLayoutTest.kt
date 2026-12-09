package com.safeloop.app

import org.junit.Assert.*
import org.junit.Test

class EmergencyLayoutTest {
    @Test fun callStagesFollowWireframeOrder() {
        val call = WorkerCall("c", subject = "worker", stage = "peer")
        assertEquals(CallStage.CALLING, call.stageFor("worker"))
        assertEquals(CallStage.INCOMING, call.stageFor("me"))
        val accepted = call.accept("me")
        assertEquals(CallStage.GOING, accepted.stageFor("me"))
        assertEquals(CallStage.OTHER_RESPONDER, accepted.stageFor("other"))
        val arrived = accepted.arrive("me")
        assertEquals(CallStage.ARRIVED, arrived.stageFor("me"))
        val observed = arrived.observe("me", "conscious")
        assertEquals(CallStage.WRAP_UP, observed.stageFor("me"))
        assertEquals(CallStage.CLOSED, observed.verify("me", null).stageFor("me"))
    }

    @Test fun emergencyStripNeverLeaves119Hidden() {
        // 3-4는 아래 고정 버튼에 119가 있어 띠가 없어도 된다.
        assertFalse(emergencyStripVisible(CallStage.INCOMING, scrolled = false))
        assertFalse(emergencyStripVisible(CallStage.INCOMING, scrolled = true))
        // 3-6은 맨 위 119가 보일 때만 띠를 숨기고, 스크롤해 가려지면 띠를 다시 보인다.
        assertFalse(emergencyStripVisible(CallStage.ARRIVED, scrolled = false))
        assertTrue(emergencyStripVisible(CallStage.ARRIVED, scrolled = true))
        CallStage.entries.filter { it != CallStage.INCOMING && it != CallStage.ARRIVED }
            .forEach { assertTrue(it.name, emergencyStripVisible(it, scrolled = false)) }
        assertTrue(emergencyStripVisible(null, scrolled = false))
    }

    @Test fun nextStepOrScreenStartsFromTop() {
        // 도착했어요(3-5 → 3-6), 상태 알리기(3-6 → 3-7), 보고서 열기는 모두 새 스크롤로 시작한다.
        assertNotEquals(sheetScrollKey("call:c", CallStage.GOING), sheetScrollKey("call:c", CallStage.ARRIVED))
        assertNotEquals(sheetScrollKey("call:c", CallStage.ARRIVED), sheetScrollKey("call:c", CallStage.WRAP_UP))
        assertNotEquals(sheetScrollKey("call:c", CallStage.WRAP_UP), sheetScrollKey("report:c", null))
        // 같은 단계에서 폴링으로 내용이 바뀌어도 스크롤은 그대로 둔다.
        assertEquals(sheetScrollKey("call:c", CallStage.GOING), sheetScrollKey("call:c", CallStage.GOING))
    }

    @Test fun timerShrinksToFitButNotBelowMinimum() {
        assertEquals(160, timerRingSize(viewport = 600, above = 200, min = 96, max = 160))
        assertEquals(120, timerRingSize(viewport = 320, above = 200, min = 96, max = 160))
        assertEquals(96, timerRingSize(viewport = 250, above = 200, min = 96, max = 160))
    }

    @Test fun selfCheckDialogKeepsButtonsAboveNavigationBar() {
        // 720×1280 화면, 상태 바 48px, 내비게이션 바 96px → 안전 영역 48~1184.
        // 에뮬레이터에서 본 대화상자: 상태 바 아래(48)에서 1280px 높이로 그려져 화면 밖까지 내려감.
        assertEquals(0 to 144, dialogSafePadding(dialogTop = 48, dialogHeight = 1280, safeTop = 48, safeBottom = 1184))
        // 화면 전체를 덮는 대화상자라면 상태 바·내비게이션 바만큼 비운다.
        assertEquals(48 to 96, dialogSafePadding(dialogTop = 0, dialogHeight = 1280, safeTop = 48, safeBottom = 1184))
        // 이미 안전 영역 안이면 비우지 않는다.
        assertEquals(0 to 0, dialogSafePadding(dialogTop = 48, dialogHeight = 1136, safeTop = 48, safeBottom = 1184))
    }

    @Test fun tapRightAfterShiftIsDropped() {
        assertFalse(shiftAccepts(movedAt = 1_000, now = 1_000))
        assertFalse(shiftAccepts(movedAt = 1_000, now = 1_000 + SHIFT_GUARD_MS - 1))
        assertTrue(shiftAccepts(movedAt = 1_000, now = 1_000 + SHIFT_GUARD_MS))
    }

    @Test fun sheetNoteStaysOnlyForSameStep() {
        // 3-5에서 도착했어요 → 3-6에 뜬 문구는 3-6 동안 남고(4초 뒤 빠지며 상태 선택이 밀리지 않게), 3-7로 넘어가면 지운다.
        val note = SheetNote(sheetScrollKey("call:c", CallStage.ARRIVED), "응답을 저장했어요.")
        assertEquals("응답을 저장했어요.", note.textFor(sheetScrollKey("call:c", CallStage.ARRIVED)))
        assertNull(note.textFor(sheetScrollKey("call:c", CallStage.WRAP_UP)))
        assertNull(note.textFor(null))
        assertNull((null as SheetNote?).textFor("call:c|ARRIVED"))
    }
}

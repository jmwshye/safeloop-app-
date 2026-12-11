package com.safeloop.app

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 12/10 출근 직후 화면: 큰 버튼은 하나만, 작업 전 확인은 남은 개수로 저장 버튼을 설명한다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1500dp")
class TodayPrimaryActionTest {
    @get:Rule val rule = createComposeRule()
    // 실제 현장에 연결된 출근 상태. 체험 모드는 감시 꺼짐 안내를 보이지 않는다.
    private val working = WorkerState.preview().attend().let { s ->
        val shift = s.work.first { it.end == null && !it.sample }
        s.copy(preview = false, lastSyncedAt = 1L, siteId = "site", liveAttendanceId = shift.id, work = s.work.map { if (it.id == shift.id) it.copy(siteId = "site") else it })
    }

    @Test fun monitorOffMakesTurningItOnTheOnlyBigButton() {
        var turnedOn: Boolean? = null
        rule.setContent { WorkerTheme { TodayAction(working.copy(monitoring = false), false, {}, {}, onMonitoring = { turnedOn = it }) } }
        rule.onNodeWithText("감시 켜기").performClick()
        assertEquals(true, turnedOn)
        assertEquals(0, rule.onAllNodesWithText("3가지 확인하기").fetchSemanticsNodes().size)
    }

    @Test fun monitorOnKeepsChecklistButton() {
        rule.setContent { WorkerTheme { TodayAction(working.copy(monitoring = true), false, {}, {}) } }
        rule.onNodeWithText("3가지 확인하기").assertExists()
        assertEquals(0, rule.onAllNodesWithText("감시 켜기").fetchSemanticsNodes().size)
    }

    @Test fun monitorOffCardHasNoSecondButton() {
        var turnedOn: Boolean? = null
        rule.setContent { WorkerTheme { HomePage(working.copy(monitoring = false), onMonitoring = { turnedOn = it }) } }
        rule.onNodeWithText("움직임 감시가 꺼져 있어요").assertExists()
        // 안내 상자에는 버튼이 없고, 화면 전체에서 "감시 켜기"는 한 번만 나온다.
        assertEquals(1, rule.onAllNodesWithText("감시 켜기").fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithText("3가지 확인하기").fetchSemanticsNodes().size)
        rule.onNodeWithText("감시 켜기").performClick()
        assertEquals(true, turnedOn)
    }

    @Test fun themeBreaksKoreanByWord() {
        // 앱 전체 글자는 한글을 단어 단위로 줄바꿈한다(12/10). 폰 언어가 영어여도 한글 규칙을 쓴다.
        var style: androidx.compose.ui.text.TextStyle? = null
        rule.setContent { WorkerTheme { style = androidx.compose.material3.LocalTextStyle.current } }
        rule.waitForIdle()
        assertEquals(androidx.compose.ui.text.style.LineBreak.WordBreak.Phrase, style!!.lineBreak.wordBreak)
        assertEquals("ko", style!!.localeList!!.first().language)
    }

    @Test fun checklistSaveSaysHowManyAreLeft() {
        assertEquals("0/3 선택함 · 3개 더 골라 주세요", checklistSaveLabel(checklistDone(listOf("", "", ""))))
        assertEquals("2/3 선택함 · 1개 더 골라 주세요", checklistSaveLabel(checklistDone(listOf("확인", "모름", ""))))
        assertEquals("저장", checklistSaveLabel(checklistDone(listOf("확인", "모름", "개선 필요"))))
    }

    @Test fun checklistSaveTurnsOnAfterThirdChoice() {
        var saved: List<String>? = null
        rule.setContent {
            WorkerTheme {
                val choice = rememberChecklist(listOf("확인", "모름", ""))
                androidx.compose.foundation.layout.Column {
                    ChecklistSheet(choice)
                    ChecklistActions(choice, false) { saved = it }
                }
            }
        }
        rule.onNodeWithText("2/3 선택함", substring = true).assertIsNotEnabled()
        rule.onAllNodesWithText("확인")[2].performClick()
        rule.onNodeWithText("저장").assertIsEnabled().performClick()
        assertEquals(listOf("확인", "모름", "확인"), saved)
    }
}

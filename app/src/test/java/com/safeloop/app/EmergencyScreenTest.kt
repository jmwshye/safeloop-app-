package com.safeloop.app

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 360×640dp 폰(상태 바 24dp, 내비게이션 바 48dp)에서 긴급 화면이 119와 주 버튼을 가리지 않는지 본다. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class EmergencyScreenTest {
    @get:Rule val rule = createComposeRule()

    private fun selfCheck(fontScale: Float) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                WorkerTheme {
                    Box(Modifier.size(360.dp, 568.dp)) {
                        SelfCheckContent(remaining = 12L, busy = false, canListen = false, preview = true, onSafe = {}, onHelp = {}, onDial = {})
                    }
                }
            }
        }
    }

    private fun assertTimerClearOfButtons() {
        val timer = rule.onNodeWithTag(SELF_CHECK_TIMER).getBoundsInRoot()
        val okay = rule.onNodeWithText("괜찮아요").getBoundsInRoot()
        assertTrue("타이머 아래 ${timer.bottom}가 괜찮아요 위 ${okay.top}를 넘음", timer.bottom <= okay.top)
        assertTrue("타이머가 너무 작음 ${timer.bottom - timer.top}", timer.bottom - timer.top >= 96.dp)
        // 버튼 세 개가 모두 화면 안에 있다.
        listOf("괜찮아요", "119 전화", "도움이 필요해요").forEach {
            assertTrue(it, rule.onNodeWithText(it).getBoundsInRoot().bottom <= 568.dp)
        }
    }

    @Test fun selfCheckTimerStaysClearOfButtons() {
        selfCheck(1f)
        assertTimerClearOfButtons()
    }

    @Test fun selfCheckTimerStaysClearOfButtonsWithLargeText() {
        selfCheck(1.5f)
        assertTimerClearOfButtons()
    }

    @Test fun nextStepResetsSheetScroll() {
        var key by mutableStateOf(sheetScrollKey("call:c", CallStage.GOING))
        lateinit var scroll: ScrollState
        rule.setContent {
            scroll = rememberSheetScroll(key)
            Column(Modifier.size(100.dp).verticalScroll(scroll)) { Box(Modifier.size(100.dp, 1000.dp)) }
        }
        rule.runOnIdle { scroll.dispatchRawDelta(500f) }
        rule.runOnIdle { assertTrue(scroll.value > 0) }
        // 같은 단계에서 다시 그려지면 스크롤을 지킨다.
        rule.runOnIdle { key = sheetScrollKey("call:c", CallStage.GOING) }
        rule.runOnIdle { assertTrue(scroll.value > 0) }
        // 도착했어요를 누르면 3-6이 맨 위(119)부터 보인다.
        rule.runOnIdle { key = sheetScrollKey("call:c", CallStage.ARRIVED) }
        rule.runOnIdle { assertEquals(0, scroll.value) }
    }

    @Test fun incomingActionsKeep119EvenWhenNotInvited() {
        var dialed = 0
        val responses = mutableListOf<String>()
        val live = WorkerState.live("me", "작업자")
        val call = WorkerCall("c", subject = "worker", subjectName = "박철수", stage = "peer")
        var invited by mutableStateOf(true)
        rule.setContent {
            WorkerTheme {
                Column {
                    val recipients = if (invited) listOf(CallRecipient("me", "가짜 동료", "buddy", "sent")) else emptyList()
                    IncomingCallActions(call.copy(recipients = recipients), live, busy = false, onDial = { dialed++ }, onFailed = {}) { r, _ -> responses += r }
                }
            }
        }
        rule.onNodeWithText("확인하러 갈게요").performClick()
        rule.onNodeWithText("119 전화").performClick()
        assertEquals(listOf("accepted"), responses)
        assertEquals(1, dialed)
        // 초대 목록에 없어도 119는 누를 수 있다.
        invited = false
        rule.onNodeWithText("확인하러 갈게요").assertIsNotEnabled()
        rule.onNodeWithText("119 전화").assertIsEnabled().performClick()
        assertEquals(2, dialed)
    }
}

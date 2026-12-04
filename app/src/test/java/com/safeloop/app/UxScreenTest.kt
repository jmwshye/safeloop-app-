package com.safeloop.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1500dp-xhdpi")
class UxScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test fun emergencyAlertAsksBeforeTurningOff() {
        var emergency by mutableStateOf(true)
        val changes = mutableListOf<Pair<Boolean, Boolean>>()
        rule.setContent {
            WorkerTheme { Column { NotificationSwitches(emergency, site = true, busy = false) { e, s -> changes += e to s; emergency = e } } }
        }
        // 스위치를 끄려 해도 바로 끄지 않고 묻는다(U17).
        rule.onAllNodes(isToggleable())[0].performClick()
        assertTrue(changes.isEmpty())
        rule.onNodeWithText("긴급 안전 확인을 끌까요?").assertExists()
        rule.onNodeWithText("켜 두기").performClick()
        assertTrue(changes.isEmpty())
        rule.onNodeWithText("긴급 안전 확인을 끌까요?").assertDoesNotExist()
        // 확인하면 끄고, 꺼져 있는 동안 계속 알린다.
        rule.onAllNodes(isToggleable())[0].performClick()
        rule.onNodeWithText("알림 끄기").performClick()
        assertEquals(listOf(false to true), changes)
        rule.onNodeWithText("긴급 안전 확인이 꺼져 있어요. 동료 호출을 휴대폰 알림으로 받지 못해요.").assertExists()
        // 다시 켤 때는 묻지 않는다.
        rule.onAllNodes(isToggleable())[0].performClick()
        assertEquals(true to true, changes.last())
    }

    @Test fun savedPeerPhotoReturnsToProgress() {
        val state = WorkerState.preview().attend()
        var camera by mutableStateOf<CapturedImage?>(CapturedImage("preview", "peer_check", "preview-buddy", "missing.jpg", false))
        val actions = WorkerActions(dial = {}, capture = { _, _ -> }, attend = {}, monitor = {}, export = { _, _, _, _ -> }, notificationSettings = {}, notifications = {},
            cameraResult = camera, consumeCamera = { camera = null })
        var pending: (() -> Unit)? = null
        rule.setContent {
            WorkerTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PeerSheet(state, busy = false, actions = actions.copy(cameraResult = camera), discardPhoto = {}, onDone = {}) { observed, photo, saved ->
                        assertEquals("착용", observed); assertEquals("missing.jpg", photo); pending = saved
                    }
                }
            }
        }
        rule.onNodeWithText("사진과 확인 저장").performClick()
        // 저장이 끝나기 전에는 그대로 둔다.
        rule.onNodeWithText("사진과 확인 저장").assertExists()
        // 저장되면 찍은 사진의 저장 화면을 닫는다(U26).
        rule.runOnIdle { pending!!.invoke() }
        rule.onNodeWithText("사진과 확인 저장").assertDoesNotExist()
        rule.onNodeWithText("서로 한 장씩", substring = true).assertExists()
    }

    @Test fun disconnectAsksAboutPhoneMedia() {
        val media = LocalMedia(listOf(java.io.File("a.jpg"), java.io.File("b.jpg")), listOf(java.io.File("c.mp4")))
        var deleted = 0; var kept = 0
        var current by mutableStateOf(media)
        rule.setContent { WorkerTheme { Column { DisconnectChoice(current, busy = false, onDelete = { deleted++ }) { kept++ } } } }
        // 이 폰에 남은 사진·상황 영상이 있으면 지울지 남길지 묻는다(U22).
        rule.onNodeWithText("이 폰에 남은 사진 2장 · 상황 영상 1개").assertExists()
        rule.onNodeWithText("상황 영상은 이 폰에만 있어요", substring = true).assertExists()
        rule.onNodeWithText("사진·영상 지우고 전환").performClick()
        rule.onNodeWithText("남기고 전환").performClick()
        assertEquals(1 to 1, deleted to kept)
        // 없으면 지금처럼 버튼 하나다.
        current = LocalMedia()
        rule.onNodeWithText("사진·영상 지우고 전환").assertDoesNotExist()
        rule.onNodeWithText("체험 모드로 전환").performClick()
        assertEquals(2, kept)
    }
}

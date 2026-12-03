package com.safeloop.app

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable

/** 긴급 대응 시트의 단계. 와이어프레임 번호와 맞춘다. */
enum class CallStage { CLOSED, CALLING, OTHER_RESPONDER, INCOMING, GOING, ARRIVED, WRAP_UP }

fun WorkerCall.stageFor(uid: String): CallStage = when {
    status == "closed" -> CallStage.CLOSED
    isSubject(uid) -> CallStage.CALLING                                  // 3-3
    acceptedBy != null && acceptedBy != uid -> CallStage.OTHER_RESPONDER
    acceptedBy == null -> CallStage.INCOMING                             // 3-4
    arrivedAt == null -> CallStage.GOING                                 // 3-5
    observation == null -> CallStage.ARRIVED                             // 3-6
    else -> CallStage.WRAP_UP                                            // 3-7
}

/**
 * 시트 아래 119 띠를 보일지.
 * 3-4는 아래 고정 버튼에 119가 있어 띠를 숨긴다.
 * 3-6은 맨 위에 큰 119가 있어 띠를 숨기지만, 스크롤해 위 119가 가려지면 띠를 다시 보인다.
 */
fun emergencyStripVisible(stage: CallStage?, scrolled: Boolean): Boolean = when (stage) {
    CallStage.INCOMING -> false
    CallStage.ARRIVED -> scrolled
    else -> true
}

/** 시트 화면이나 긴급 단계가 바뀌면 스크롤을 맨 위로 되돌린다. 앞 화면 스크롤을 이어받아 119가 가려지지 않게. */
fun sheetScrollKey(route: String?, stage: CallStage?): String = "$route|${stage ?: ""}"

@Composable fun rememberSheetScroll(key: Any?): ScrollState =
    rememberSaveable(key, saver = ScrollState.Saver) { ScrollState(0) }

/**
 * 3-1 원형 타이머 크기. 위쪽 글자가 차지하고 남은 높이에 맞춰 줄여, 큰 글자·작은 화면에서도
 * 아래 고정 버튼이 타이머를 덮지 않게 한다. 남은 높이가 최소보다 작으면 최소 크기로 두고 스크롤한다.
 */
fun timerRingSize(viewport: Int, above: Int, min: Int, max: Int): Int = (viewport - above).coerceIn(min, max)

/**
 * 3-1 대화상자에서 위·아래로 비워 둘 픽셀(위, 아래). 모두 화면 좌표다.
 * 대화상자가 안전 영역(safeTop~safeBottom) 밖으로 걸친 만큼만 비운다.
 */
fun dialogSafePadding(dialogTop: Int, dialogHeight: Int, safeTop: Int, safeBottom: Int): Pair<Int, Int> =
    (safeTop - dialogTop).coerceAtLeast(0) to (dialogTop + dialogHeight - safeBottom).coerceAtLeast(0)

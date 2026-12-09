package com.safeloop.app

import android.os.SystemClock
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot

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

/** 이 동료가 `지금 갈 수 없어요`를 눌렀다(U13). */
fun WorkerCall.declinedBy(uid: String) = recipients.any { it.id == uid && it.declinedAt != null }

/** 3-4에서 수락·거절을 누를 수 있는지. 체험 모드는 초대 목록이 없다. */
fun WorkerCall.canAnswer(uid: String, preview: Boolean) =
    !declinedBy(uid) && (preview || recipients.any { it.id == uid })

/** 체험 모드에서 `지금 갈 수 없어요`. 서버처럼 내 초대에 거절 시각을 남긴다. */
fun WorkerCall.declineLocally(uid: String, name: String, at: Long): WorkerCall {
    val mine = recipients.firstOrNull { it.id == uid }?.copy(declinedAt = at) ?: CallRecipient(uid, name, "buddy", "sent", declinedAt = at)
    return copy(recipients = recipients.filter { it.id != uid } + mine)
}

/** 서버 알림 상태(incident_pushes.status)를 화면 글자로. 발송 불가를 `발송 대기`로 쓰지 않는다(U14). */
fun deliveryLabel(status: String?) = when (status) {
    "sent" -> "발송 · 수신 미확인"
    "unavailable" -> "발송 불가"
    "failed" -> "발송 실패"
    "cancelled" -> "발송 취소"
    else -> "발송 대기"
}

/**
 * 3-3 머리. 수락 뒤에는 `동료를 부르고 있어요`로 두지 않고(U29),
 * 모든 알림이 발송 불가·실패면 `알렸어요`라고 쓰지 않는다(U14).
 */
fun callingHeadline(c: WorkerCall, preview: Boolean): Pair<String, String> {
    val dial = "움직일 수 있으면 119를 누르세요."
    val responder = c.recipients.firstOrNull { it.acceptedAt != null && it.declinedAt == null }?.name
    if (c.acceptedBy != null) return (if (c.arrivedAt != null) "동료가 도착했어요" else "동료가 오고 있어요") to
        "${responder?.let { "$it 님이" } ?: "동료가"} ${if (c.arrivedAt != null) "현장에 도착했어요" else "확인하러 오고 있어요"}. $dial"
    if (preview) return "동료를 부르고 있어요" to "안전 동료와 반장님께 알렸어요. $dial"
    val who = callAudience(c.recipients)
    val reached = c.recipients.any { it.delivery == "sent" || it.receivedAt != null || it.openedAt != null || it.declinedAt != null }
    val undeliverable = c.recipients.isNotEmpty() && c.recipients.all { it.delivery in setOf("unavailable", "failed", "cancelled") }
    return "동료를 부르고 있어요" to when {
        reached -> "$who 알림을 보냈어요. $dial"
        undeliverable -> "알림을 보내지 못했어요. 주변 동료나 반장님께 직접 연락하세요. $dial"
        else -> "$who 알리고 있어요. $dial"
    }
}

/** 실제로 부른 사람만 쓴다. 지정 동료가 없는데 `안전 동료`라고 쓰지 않는다. 대상이 아직 없으면 예정된 순서대로 쓴다. */
internal fun callAudience(recipients: List<CallRecipient>): String {
    if (recipients.isEmpty()) return "안전 동료와 반장님께"
    val roles = recipients.map { it.role }.toSet()
    val peers = listOfNotNull("안전 동료".takeIf { "buddy" in roles }, "주변 동료".takeIf { roles.any { it != "buddy" && it != "foreman" } })
    val foreman = "foreman" in roles
    return when {
        peers.isEmpty() -> "반장님께"
        !foreman -> peers.joinToString("와 ") + "에게"
        else -> peers.joinToString(", ") + "와 반장님께"
    }
}

/** 3-3 머리 표시. 본인이 답했으면 `안전 미확인`(무응답)으로 쓰지 않는다(U29). */
fun callingStatus(c: WorkerCall): String? = when (c.workerResponse) {
    "help_needed" -> "본인이 도움 요청"
    "okay" -> "본인이 괜찮다고 응답"
    else -> null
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

/**
 * 긴급 시트에서 버튼이 밀린 직후의 누름을 무시하는 시간.
 * 폴링으로 안내 문구가 끼거나 빠지면 버튼이 움직이는데, 이미 손이 가던 누름은 밀리기 전 자리를 노린 것이다(U2).
 */
const val SHIFT_GUARD_MS = 600L

fun shiftAccepts(movedAt: Long, now: Long): Boolean = now - movedAt >= SHIFT_GUARD_MS

/** 긴급 시트 하나의 밀림 감시. 시트 틀이 움직여도(열림·끌기) 안의 버튼을 잠깐 막는다. */
class ShiftGuard(internal val clock: () -> Long = { SystemClock.uptimeMillis() }) {
    private var frame: Offset? = null
    internal var frameMovedAt = Long.MIN_VALUE / 2
        private set
    fun placeFrame(position: Offset) { if (position != frame) { frame = position; frameMovedAt = clock() } }
}

/** 버튼 자리를 잴 기준. 스크롤 안 내용은 스크롤된 내용 자체를 기준으로 삼아, 스크롤은 밀림으로 치지 않는다. */
class ShiftRegion(internal val guard: ShiftGuard) {
    internal var coordinates: LayoutCoordinates? = null
}

internal class ShiftTracker(private val region: ShiftRegion) {
    private var position: Offset? = null
    private var movedAt = Long.MIN_VALUE / 2
    fun place(c: LayoutCoordinates) {
        val offset = region.coordinates?.takeIf { it.isAttached }?.localPositionOf(c, Offset.Zero) ?: c.positionInRoot()
        if (offset != position) { position = offset; movedAt = region.guard.clock() }
    }
    fun accepts(): Boolean = shiftAccepts(maxOf(movedAt, region.guard.frameMovedAt), region.guard.clock())
}

val LocalShiftRegion = staticCompositionLocalOf<ShiftRegion?> { null }

@Composable fun ProvideShiftRegion(region: ShiftRegion?, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalShiftRegion provides region, content = content)

fun Modifier.shiftFrame(guard: ShiftGuard?): Modifier = if (guard == null) this else onGloballyPositioned { guard.placeFrame(it.positionInRoot()) }
fun Modifier.shiftRegion(region: ShiftRegion?): Modifier = if (region == null) this else onGloballyPositioned { region.coordinates = it }

/**
 * 긴급 시트 안 버튼·선택 줄의 누름. 버튼이 방금 움직였으면 누름을 버린다.
 * 119는 exempt로 넘겨 막지 않는다. 잘못 눌려도 전화 화면만 열리고, 막으면 119를 바로 누를 수 없다.
 */
@Composable internal fun guardedClick(onClick: () -> Unit, exempt: Boolean = false): Pair<Modifier, () -> Unit> {
    val region = LocalShiftRegion.current
    if (region == null || exempt) return Modifier to onClick
    val tracker = remember(region) { ShiftTracker(region) }
    val latest by rememberUpdatedState(onClick)
    return Modifier.onGloballyPositioned(tracker::place) to { if (tracker.accepts()) latest() }
}

/** 시트 안 안내 문구. 같은 화면·단계에서는 사라지지 않게 붙들어, 4초 뒤 문구가 빠지며 버튼이 위로 밀리지 않게 한다. */
data class SheetNote(val key: String, val text: String)
fun SheetNote?.textFor(key: String?): String? = this?.takeIf { it.key == key }?.text

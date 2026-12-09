package com.safeloop.app

/**
 * 12/2 방향 전환(헌장)으로 끈 기능. 고민한 기록으로 코드는 남기고 화면과 동작만 막는다.
 * 다시 쓰려면 값을 true로 바꾼다. 끈 기능의 단위 테스트는 그대로 돌린다.
 */
object Features {
    /** 현장 3D·층 추정 탭. 층은 기압 상대 높이 범위로만 표시하기로 했다. */
    const val SITE_TAB = false
    /** 말로 작업 남기기. */
    const val TASK_VOICE = false
    /** 고위험 작업 시작 60분 뒤 "끝나셨나요?" 확인. 12/9 묻지 않기로 정함: 기획서에 없고, 높은 곳에서 폰을 보게 만든다. 말로 작업 남기기를 다시 켜도 꺼 둔다. */
    const val HIGH_RISK_END_CHECK = false
    /** 13:00·15:30 휴식 복귀 예약 체크인(체험 모드에서 기기가 만드는 것). 서버 쪽 예약은 서버 변경 메모에 적는다. */
    const val BREAK_CHECK_INS = false
    /** 나의 안전 온도·이력 카드. */
    const val SAFETY_TEMPERATURE = false
    /** 찾기용 사이렌·손전등. 꺼도 본인에게 들려주는 안내 음성은 남긴다. */
    const val FINDING_BEACON = false
}

package com.safeloop.app

/**
 * 12/2 방향 전환(헌장)으로 끈 기능. 고민한 기록으로 코드는 남기고 화면과 동작만 막는다.
 * 다시 쓰려면 값을 true로 바꾼다. 끈 기능의 단위 테스트는 그대로 돌린다.
 */
object Features {
    /** 현장 3D·층 추정 탭. 층은 기압 상대 높이 범위로만 표시하기로 했다. */
    const val SITE_TAB = false
    /** 말로 작업 남기기와 "고위험 작업 끝나셨나요?" 확인. */
    const val TASK_VOICE = false
    /** 13:00·15:30 휴식 복귀 예약 체크인(체험 모드에서 기기가 만드는 것). 서버 쪽 예약은 서버 변경 메모에 적는다. */
    const val BREAK_CHECK_INS = false
    /** 나의 안전 온도·이력 카드. */
    const val SAFETY_TEMPERATURE = false
    /** 찾기용 사이렌·손전등. 꺼도 본인에게 들려주는 안내 음성은 남긴다. */
    const val FINDING_BEACON = false

    /**
     * 아직 켜지 않은 기능: 감시 중 블루투스 신호 내기와 사건 직후 10초 듣기(설계-블루투스-근접.md).
     * 작업자 안내 문구와 서버 형식(bleToken, nearby)이 정해지면 켠다. 개발용 빌드에서는 측정 화면에서 따로 켤 수 있다.
     */
    const val BLE_PROXIMITY = false
}

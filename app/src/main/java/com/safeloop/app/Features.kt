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
     * 12/8 기상청 기준 높이 추정(시험 중). 출근 직후 몇 초 기압 중앙값과 사고 뒤 기압을 서버에 따로 보낸다.
     * 출근·호출 요청과 따로 보내고 실패해도 무시한다. 호출 여부·대상을 바꾸지 않는다. 서버가 기상청 스위치를 꺼 두면 폰 값만 저장된다.
     */
    const val BAROMETER_RECORD = true
    /**
     * 기상청 기준 높이를 화면에 보이기. 시험으로 오차를 확인하고, 응답자 화면 문구("출근한 곳보다 약 …m 위")를 팀과 정하기 전까지 꺼 둔다.
     * 켜기 전에는 높이를 화면에 보이지 않는다(docs/설계-층-추정.md 7장).
     */
    const val KMA_HEIGHT = false
}

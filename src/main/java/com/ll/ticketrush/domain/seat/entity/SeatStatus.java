package com.ll.ticketrush.domain.seat.entity;

/**
 * 좌석 상태. AVAILABLE → HELD → SOLD 로 전이된다.
 * 이 status 전이가 동시성 충돌이 발생하는 "전쟁터"다.
 *
 *  AVAILABLE : 예매 가능
 *  HELD      : 임시 점유(결제 대기). 일정 시간(holdTimeoutSeconds) 내 미결제 시 다시 AVAILABLE 로 회수.
 *  SOLD      : 결제 완료(판매 확정)
 */
public enum SeatStatus {
    AVAILABLE, HELD, SOLD
}

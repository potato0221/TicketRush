package com.ll.ticketrush.domain.reservation.entity;

/**
 * 예매 상태.
 *  HOLD      : 좌석 임시 점유(결제 대기)
 *  CONFIRMED : 결제 완료(예매 확정)
 *  CANCELED  : 취소(점유 만료 포함)
 */
public enum ReservationStatus {
    HOLD, CONFIRMED, CANCELED
}

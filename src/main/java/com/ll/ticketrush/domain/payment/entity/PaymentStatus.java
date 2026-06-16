package com.ll.ticketrush.domain.payment.entity;

/**
 * 결제 상태. Phase 0 은 실제 PG 없이 모의(mock) 처리한다.
 *  PENDING : 결제 시도 생성
 *  PAID    : 결제 성공
 *  FAILED  : 결제 실패
 *  CANCELED: 결제 취소/환불
 */
public enum PaymentStatus {
    PENDING, PAID, FAILED, CANCELED
}

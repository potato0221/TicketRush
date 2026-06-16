package com.ll.ticketrush.domain.seat.entity;

/**
 * 좌석 등급. (가격은 Seat 에 직접 둔다 — 같은 등급이라도 회차별로 다를 수 있으므로)
 */
public enum SeatGrade {
    VIP, R, S, A
}

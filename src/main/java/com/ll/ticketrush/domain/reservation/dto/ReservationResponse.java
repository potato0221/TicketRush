package com.ll.ticketrush.domain.reservation.dto;

import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.domain.reservation.entity.ReservationStatus;

import java.time.LocalDateTime;

public record ReservationResponse(
        Long id,
        Long memberId,
        Long seatId,
        ReservationStatus status,
        LocalDateTime expiresAt
) {
    public static ReservationResponse from(Reservation r) {
        return new ReservationResponse(
                r.getId(),
                r.getMember().getId(),
                r.getSeat().getId(),
                r.getStatus(),
                r.getExpiresAt()
        );
    }
}

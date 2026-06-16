package com.ll.ticketrush.domain.payment.dto;

import com.ll.ticketrush.domain.payment.entity.Payment;
import com.ll.ticketrush.domain.payment.entity.PaymentStatus;

public record PaymentResponse(
        Long id,
        Long reservationId,
        int amount,
        PaymentStatus status,
        String pgTxId
) {
    public static PaymentResponse from(Payment p) {
        return new PaymentResponse(
                p.getId(),
                p.getReservation().getId(),
                p.getAmount(),
                p.getStatus(),
                p.getPgTxId()
        );
    }
}

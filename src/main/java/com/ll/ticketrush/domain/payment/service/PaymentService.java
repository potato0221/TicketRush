package com.ll.ticketrush.domain.payment.service;

import com.ll.ticketrush.domain.payment.entity.Payment;
import com.ll.ticketrush.domain.payment.repository.PaymentRepository;
import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.domain.reservation.repository.ReservationRepository;
import com.ll.ticketrush.global.exceptions.GlobalException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 결제 서비스. Phase 0 은 실제 PG 없이 모의(mock) 즉시 승인 처리한다.
 * 결제가 성공하면 예매(HOLD → CONFIRMED) + 좌석(HELD → SOLD) 이 확정된다.
 *
 * (Phase 5 에서 결제 성공 "후처리" - 알림/정산/통계 - 를 Kafka 이벤트로 분리한다.)
 */
@Service
@RequiredArgsConstructor
public class PaymentService {

    private final ReservationRepository reservationRepository;
    private final PaymentRepository paymentRepository;

    @Transactional
    public Payment pay(Long reservationId) {
        Reservation reservation = reservationRepository.findById(reservationId)
                .orElseThrow(() -> GlobalException.notFound("예매를 찾을 수 없습니다: " + reservationId));

        // 예매 확정 (HOLD 상태/만료 여부 검증 포함)
        reservation.confirm(LocalDateTime.now());
        // 좌석 판매 확정
        reservation.getSeat().markSold();

        // 모의 PG 승인
        Payment payment = Payment.builder()
                .reservation(reservation)
                .amount(reservation.getSeat().getPrice())
                .build();
        payment.markPaid("MOCK-" + UUID.randomUUID());

        return paymentRepository.save(payment);
    }
}

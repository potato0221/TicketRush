package com.ll.ticketrush.domain.payment.service;

import com.ll.ticketrush.domain.payment.entity.Payment;
import com.ll.ticketrush.domain.payment.repository.PaymentRepository;
import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import com.ll.ticketrush.domain.reservation.repository.ReservationRepository;
import com.ll.ticketrush.global.exceptions.GlobalException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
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
    private final ApplicationEventPublisher eventPublisher;   // Phase 5 ① — 확정 후처리 이벤트 발행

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
        Payment saved = paymentRepository.save(payment);

        // ───────────────────────────────────────────────────────────────
        // Phase 5 ① — 확정 후처리(알림/정산/통계)를 이벤트로 발행.
        // ※ "이벤트로 분리됐다"는 착각 주의: 기본 @EventListener 는 이 스레드에서, 지금 이
        //    @Transactional 트랜잭션 안에서, 동기로 실행된다.
        //    → 후처리 지연이 pay() 응답에 합산되고(지연), 후처리가 예외를 던지면 이 결제까지
        //      통째로 롤백된다(롤백 전파). 그 문제를 ②에서 Kafka 로 끊는다.
        // ───────────────────────────────────────────────────────────────
        eventPublisher.publishEvent(new ReservationConfirmedEvent(
                reservation.getId(),
                reservation.getMember().getId(),
                reservation.getSeat().getPerformance().getId(),
                reservation.getSeat().getId(),
                payment.getAmount(),
                LocalDateTime.now()
        ));

        return saved;
    }
}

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
        // Phase 5 ② — 확정 사실을 인메모리 이벤트로 발행한다(여기까지는 ①과 동일).
        // 단, 이 이벤트를 받는 건 이제 ReservationConfirmedKafkaBridge 하나뿐이고,
        // 그 다리가 @TransactionalEventListener(AFTER_COMMIT) 로 "커밋 성공 후에만" Kafka 로 중계한다.
        //   → 롤백되면 발행 안 됨(롤백 전파 차단), 실제 후처리는 별도 컨슈머에서 비동기(지연 분리).
        // (실제 알림/정산/통계 일은 각 @KafkaListener 컨슈머가 한다.)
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

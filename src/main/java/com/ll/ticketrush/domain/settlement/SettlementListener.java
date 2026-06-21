package com.ll.ticketrush.domain.settlement;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import com.ll.ticketrush.global.redis.IdempotencyGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 후처리 ②: 판매액 정산 원장 기록 — <b>Phase 5 ② Kafka Consumer + ③ 멱등</b>.
 *
 * <p>정산은 본래 별도 시스템/배치라 결제와 한 트랜잭션에 묶일 이유가 없었다.
 * {@code groupId="settlement"} 컨슈머 그룹으로 독립 수신. 중복 적립을 막기 위해
 * {@link IdempotencyGuard} 로 같은 예매 재처리를 건너뛴다(정산은 돈이라 중복이 특히 치명적).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SettlementListener {

    private final IdempotencyGuard idempotency;

    @Value("${custom.postprocess.settlement-delay-ms:100}")
    private long delayMs;

    @KafkaListener(
            topics = "${custom.kafka.reservation-confirmed-topic}",
            groupId = "${custom.kafka.settlement-group:settlement}")  // 운영=settlement, 테스트=랜덤
    public void on(ReservationConfirmedEvent e) {
        if (!idempotency.firstSeen("settlement", e.reservationId())) {
            log.info("[정산] 중복 전달 감지 → 적립 건너뜀 reservation={}", e.reservationId());
            return;
        }
        sleep(delayMs);
        log.info("[정산] 매출 적립 → performance={}, amount={} ({}ms)",
                e.performanceId(), e.amount(), delayMs);
    }

    private void sleep(long ms) {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}

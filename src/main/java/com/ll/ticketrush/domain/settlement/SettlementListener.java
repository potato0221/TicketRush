package com.ll.ticketrush.domain.settlement;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 후처리 ②: 판매액 정산 원장 기록 — <b>Phase 5 ② Kafka Consumer</b>.
 *
 * <p>정산은 본래 별도 시스템/배치라 결제와 한 트랜잭션에 묶일 이유가 없었다.
 * 이제 {@code groupId="settlement"} 컨슈머 그룹으로 독립 수신해 비동기 처리한다.
 */
@Slf4j
@Component
public class SettlementListener {

    @Value("${custom.postprocess.settlement-delay-ms:100}")
    private long delayMs;

    @KafkaListener(
            topics = "${custom.kafka.reservation-confirmed-topic}",
            groupId = "settlement")
    public void on(ReservationConfirmedEvent e) {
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

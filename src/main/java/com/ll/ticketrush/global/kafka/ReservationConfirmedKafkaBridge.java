package com.ll.ticketrush.global.kafka;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Phase 5 ② — 인메모리 도메인 이벤트를 Kafka 로 중계하는 "다리".
 *
 * <p>핵심은 {@link TransactionalEventListener}{@code (AFTER_COMMIT)}:
 * {@code pay()} 의 DB 트랜잭션이 <b>커밋에 성공한 뒤에만</b> 이 메서드가 실행된다.
 * <ul>
 *   <li>결제가 롤백되면 → 이벤트는 Kafka 로 <b>안 나간다</b> (①의 롤백 전파 정반대: 핵심이 비핵심을 지배).</li>
 *   <li>발행은 별도 스레드/컨슈머로 흘러가므로 → {@code pay()} 응답에 후처리 지연이 더해지지 않는다.</li>
 * </ul>
 *
 * <p><b>아직 남은 빈틈(④에서 Outbox 로 해결)</b>: "DB 커밋 성공 직후 send 실패"는 막지 못한다(dual-write).
 * 커밋과 발행이 한 원자단위가 아니기 때문. 여기서는 {@code @EventListener}(동기) → {@code @TransactionalEventListener}
 * (커밋 후) 로 한 계단 올라선 상태.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationConfirmedKafkaBridge {

    /** 자동설정된 KafkaTemplate. 값은 JsonSerializer 가 JSON 으로 직렬화한다. */
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @Value("${custom.kafka.reservation-confirmed-topic}")
    private String topic;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void relay(ReservationConfirmedEvent event) {
        // ★파티션 키 = performanceId. 같은 회차의 확정 사건은 같은 파티션 → 그 안에서 순서보장.
        String key = String.valueOf(event.performanceId());
        kafkaTemplate.send(topic, key, event);
        log.info("[kafka-bridge] 커밋 후 발행 → topic={}, key(performanceId)={}, reservation={}",
                topic, key, event.reservationId());
    }
}

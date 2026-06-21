package com.ll.ticketrush.domain.stats;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import com.ll.ticketrush.global.redis.IdempotencyGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 후처리 ③: 실시간 판매량 통계 집계 — <b>Phase 5 ② Kafka Consumer + ③ 멱등</b>.
 *
 * <p>①에서 "통계 집계 서버 장애"가 결제를 롤백시켰다. 이제 {@code groupId="stats"} 컨슈머로
 * 분리되어, 이 컨슈머가 느리거나 죽어도 결제는 멀쩡하다(at-least-once 라 복구 후 재처리됨).
 * 단 재처리는 "중복 집계" 위험이 있어 {@link IdempotencyGuard} 로 같은 예매 중복 카운트를 막는다.
 *
 * <p>누적 집계는 메모리 카운터(학습용). 테스트가 이 값으로 "컨슈머가 비동기로 처리됐다"를 관찰한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SalesStatListener {

    private final IdempotencyGuard idempotency;

    @Value("${custom.postprocess.stats-delay-ms:80}")
    private long delayMs;

    /** 누적 판매 좌석 수(학습용 인메모리 카운터). */
    private final AtomicLong soldCount = new AtomicLong();

    @KafkaListener(
            topics = "${custom.kafka.reservation-confirmed-topic}",
            groupId = "${custom.kafka.stats-group:stats}")  // 운영=stats, 테스트=랜덤(컨텍스트 충돌 방지)
    public void on(ReservationConfirmedEvent e) {
        if (!idempotency.firstSeen("stats", e.reservationId())) {
            log.info("[통계] 중복 전달 감지 → 집계 건너뜀 reservation={}", e.reservationId());
            return;
        }
        sleep(delayMs);
        long total = soldCount.incrementAndGet();
        log.info("[통계] 판매량 +1 → performance={}, 누적={} ({}ms)",
                e.performanceId(), total, delayMs);
    }

    public long soldCount() {
        return soldCount.get();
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

package com.ll.ticketrush.domain.stats;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 후처리 ③: 실시간 판매량 통계 집계(대시보드용).
 *
 * <p>Phase 5 ① — 동기·같은 트랜잭션. "통계 따위"가 가장 비핵심인데도, 이 집계 서버가
 * 잠깐 죽어 예외를 던지면 결제 트랜잭션 전체가 롤백된다(롤백 전파). 그 시나리오를
 * {@code ConfirmPostProcessingSyncTest} 가 테스트용 실패 리스너로 재현한다.
 *
 * <p>정상 집계량은 메모리 카운터로만 둔다(학습용). 실서비스라면 Redis/DB 집계가 된다.
 */
@Slf4j
@Component
public class SalesStatListener {

    @Value("${custom.postprocess.stats-delay-ms:80}")
    private long delayMs;

    /** 누적 판매 좌석 수(학습용 인메모리 카운터). */
    private final AtomicLong soldCount = new AtomicLong();

    @EventListener
    public void on(ReservationConfirmedEvent e) {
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

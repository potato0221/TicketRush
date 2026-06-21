package com.ll.ticketrush.domain.settlement;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 후처리 ②: 판매액 정산 원장 기록.
 *
 * <p>Phase 5 ① — {@link NotificationListener} 와 동일하게 <b>동기·같은 트랜잭션</b>이라
 * 지연이 합산된다. 정산은 보통 별도 시스템/배치라 결제와 한 트랜잭션에 묶일 이유가 없는데도,
 * 지금은 묶여 있어 정산 쪽 장애가 결제를 롤백시킬 수 있다(②에서 분리).
 */
@Slf4j
@Component
public class SettlementListener {

    @Value("${custom.postprocess.settlement-delay-ms:100}")
    private long delayMs;

    @EventListener
    public void on(ReservationConfirmedEvent e) {
        sleep(delayMs);   // 정산 원장 기록 흉내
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

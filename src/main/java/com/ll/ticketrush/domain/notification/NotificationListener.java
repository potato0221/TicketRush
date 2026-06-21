package com.ll.ticketrush.domain.notification;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 후처리 ①: 예매 확정 알림(푸시/이메일) 발송 — <b>Phase 5 ② Kafka Consumer</b>.
 *
 * <p>①에서는 동기 {@code @EventListener} 라 이 지연이 {@code pay()} 에 합산됐다.
 * 이제 {@code @KafkaListener} 로 <b>별도 컨슈머 스레드</b>에서 비동기로 돈다 →
 * 느려도/실패해도 결제 응답·트랜잭션에 영향 없음.
 *
 * <p>{@code groupId="notification"}: 정산/통계와 <b>다른 컨슈머 그룹</b>이라 같은 토픽의
 * 같은 메시지를 독립적으로 받는다(fan-out).
 */
@Slf4j
@Component
public class NotificationListener {

    /** 외부 푸시/이메일 발송 지연 흉내(ms). 이제 pay() 가 아니라 이 컨슈머만 묶는다. */
    @Value("${custom.postprocess.notification-delay-ms:150}")
    private long delayMs;

    @KafkaListener(
            topics = "${custom.kafka.reservation-confirmed-topic}",
            groupId = "notification")
    public void on(ReservationConfirmedEvent e) {
        sleep(delayMs);
        log.info("[알림] 예매확정 안내 발송 → member={}, reservation={} ({}ms)",
                e.memberId(), e.reservationId(), delayMs);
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

package com.ll.ticketrush.domain.notification;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import com.ll.ticketrush.global.redis.IdempotencyGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 후처리 ①: 예매 확정 알림(푸시/이메일) 발송 — <b>Phase 5 ② Kafka Consumer + ③ 멱등</b>.
 *
 * <p>②: 동기 {@code @EventListener} → {@code @KafkaListener}(별도 컨슈머 스레드)로 분리.
 * <p>③: Kafka 는 at-least-once 라 같은 확정 사건이 두 번 올 수 있다(재시도/리밸런스). 그대로면
 * "확정 알림 두 번 발송" 사고. {@link IdempotencyGuard} 로 같은 reservationId 재처리를 건너뛴다.
 *
 * <p>{@code groupId="notification"}: 정산/통계와 다른 컨슈머 그룹(fan-out).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationListener {

    private final IdempotencyGuard idempotency;

    /** 외부 푸시/이메일 발송 지연 흉내(ms). 이제 pay() 가 아니라 이 컨슈머만 묶는다. */
    @Value("${custom.postprocess.notification-delay-ms:150}")
    private long delayMs;

    /** 실제 "발송"된 횟수(reservationId 별). 멱등이면 중복 전달돼도 1 이어야 한다(테스트 관찰용). */
    private final ConcurrentHashMap<Long, AtomicInteger> sentCount = new ConcurrentHashMap<>();

    @KafkaListener(
            topics = "${custom.kafka.reservation-confirmed-topic}",
            groupId = "${custom.kafka.notification-group:notification}")  // 운영=notification, 테스트=랜덤(컨텍스트 충돌 방지)
    public void on(ReservationConfirmedEvent e) {
        // ★멱등 가드: 이미 발송한 예매면 건너뛴다(at-least-once 중복 방어)
        if (!idempotency.firstSeen("notification", e.reservationId())) {
            log.info("[알림] 중복 전달 감지 → 발송 건너뜀 reservation={}", e.reservationId());
            return;
        }
        sleep(delayMs);                       // 외부 발송 흉내
        bumpSent(e.reservationId());          // 실제 발송 1회
        log.info("[알림] 예매확정 안내 발송 → member={}, reservation={} ({}ms)",
                e.memberId(), e.reservationId(), delayMs);
    }

    private void bumpSent(Long reservationId) {
        sentCount.computeIfAbsent(reservationId, k -> new AtomicInteger()).incrementAndGet();
    }

    /** reservationId 에 대해 실제 발송된 횟수. */
    public int sentCount(Long reservationId) {
        AtomicInteger c = sentCount.get(reservationId);
        return c == null ? 0 : c.get();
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

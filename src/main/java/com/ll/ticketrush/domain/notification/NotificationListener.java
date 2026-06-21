package com.ll.ticketrush.domain.notification;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 후처리 ①: 예매 확정 알림(푸시/이메일) 발송.
 *
 * <p><b>Phase 5 ① — 일부러 "잘못" 만든다.</b> 기본 {@link EventListener} 는
 * 발행 스레드에서 <b>동기로, pay() 의 트랜잭션 안에서</b> 실행된다.
 * 따라서 여기서 잡아먹는 시간({@code delayMs})이 그대로 {@code pay()} 응답 시간에 더해진다(지연 합산).
 * 외부 푸시/SMTP 호출은 본래 느리고 가끔 실패하는데, 그 비용을 핵심 결제가 떠안는 구조다.
 *
 * <p>Phase 5 ② 에서 Kafka Consumer 로 옮겨 결제 트랜잭션과 분리한다.
 */
@Slf4j
@Component
public class NotificationListener {

    /** 외부 푸시/이메일 발송 지연 흉내(ms). 0 으로 두면 지연 없음. */
    @Value("${custom.postprocess.notification-delay-ms:150}")
    private long delayMs;

    @EventListener
    public void on(ReservationConfirmedEvent e) {
        sleep(delayMs);   // 외부 푸시 서버 왕복을 흉내 — 동기라 pay() 가 이만큼 기다린다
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

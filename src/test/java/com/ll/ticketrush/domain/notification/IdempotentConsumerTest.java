package com.ll.ticketrush.domain.notification;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 5 ③ — <b>at-least-once 중복 소비를 멱등 가드로 막는다.</b>
 *
 * <p>Kafka 는 "정확히 한 번"이 아니라 "적어도 한 번"이다. 컨슈머가 처리 후 offset 커밋 전에 죽거나,
 * 리밸런스/프로듀서 재시도 등으로 <b>같은 메시지가 두 번 전달</b>될 수 있다. 그대로면 "확정 알림 2번".
 *
 * <p>여기서는 컨슈머 메서드를 두 번 호출해 "재전달"을 흉내내고, {@code IdempotencyGuard} 덕에
 * <b>실제 발송은 한 번</b>임을 확인한다. (가드가 없었다면 발송 카운트가 2가 된다 = 박제할 문제)
 *
 * <p>★실제 Redis 필요 (docker compose up -d redis).
 */
@SpringBootTest
class IdempotentConsumerTest {

    @Autowired NotificationListener notificationListener;
    @Autowired StringRedisTemplate redis;

    /** DB 와 무관하게 멱등 키만 쓰므로, 충돌 없는 큰 임의 id 를 쓰고 매번 멱등 기록을 비운다. */
    private static final Long RID = 999_999L;

    @BeforeEach
    void setUp() {
        redis.delete("idem:notification:" + RID);
    }

    @Test
    @DisplayName("③ 같은 사건이 두 번 전달돼도 알림은 한 번만 발송된다(멱등)")
    void duplicateDelivery_sendsOnce() {
        ReservationConfirmedEvent event = new ReservationConfirmedEvent(
                RID, 1L, 1L, 1L, 100_000, LocalDateTime.now());

        notificationListener.on(event);   // 1차 전달
        notificationListener.on(event);   // 재전달 (at-least-once 중복 흉내)

        int sent = notificationListener.sentCount(RID);

        System.out.println("════════ at-least-once 멱등 ════════");
        System.out.println(" 전달 횟수 : 2 (재전달 발생)");
        System.out.println(" 실제 발송 : " + sent + " (가드 없었다면 2)");
        System.out.println("═══════════════════════════════════");

        assertThat(sent).as("두 번 전달돼도 발송은 한 번").isEqualTo(1);
    }
}

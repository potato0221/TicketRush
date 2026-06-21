package com.ll.ticketrush.global.kafka;

import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 5 ④ — <b>컨슈머 처리 실패가 재시도 후 DLT 로 격리됨을 검증.</b>
 *
 * <p>격리된 테스트 토픽({@link #TEST_TOPIC})에 메시지를 보내고, 항상 예외를 던지는 컨슈머가
 * {@code DefaultErrorHandler} 의 재시도(총 3회)를 소진한 뒤 {@code <topic>.DLT} 로 가는 것을,
 * DLT 를 구독하는 캡처 컨슈머의 래치로 확인한다.
 *
 * <p>★실제 Redis + Kafka 필요 (docker compose up -d redis kafka).
 */
@SpringBootTest
class DltRoutingTest {

    static final String TEST_TOPIC = "dlt-routing-test";
    static final CountDownLatch DLT_LATCH = new CountDownLatch(1);
    static final AtomicInteger attempts = new AtomicInteger();

    @TestConfiguration
    static class Cfg {
        // 토픽을 미리 만들어 둠 → 캡처 컨슈머가 기동 시 .DLT 를 깔끔히 구독
        @Bean
        NewTopic dltTestTopic() {
            return TopicBuilder.name(TEST_TOPIC).partitions(3).replicas(1).build();
        }

        @Bean
        NewTopic dltTestDltTopic() {
            return TopicBuilder.name(TEST_TOPIC + ".DLT").partitions(3).replicas(1).build();
        }

        @Bean
        FailingConsumer failingConsumer() {
            return new FailingConsumer();
        }

        static class FailingConsumer {
            /** 항상 실패하는 컨슈머. 재시도(3회) 소진 후 .DLT 로 보내질 것. */
            @KafkaListener(topics = TEST_TOPIC, groupId = "dlt-test")
            public void fail(ReservationConfirmedEvent e) {
                attempts.incrementAndGet();
                throw new RuntimeException("처리 실패 흉내 reservation=" + e.reservationId());
            }

            /** DLT 를 구독해 격리된 메시지를 잡는다. */
            @KafkaListener(topics = TEST_TOPIC + ".DLT", groupId = "dlt-capture")
            public void capture(ReservationConfirmedEvent e) {
                DLT_LATCH.countDown();
            }
        }
    }

    @Autowired
    KafkaTemplate<String, Object> kafkaTemplate;

    @Test
    @DisplayName("④ 처리 실패는 재시도 3회 후 DLT 로 격리된다(파티션 안 막힘·유실 없음)")
    void processingFailure_routedToDlt() throws Exception {
        kafkaTemplate.send(TEST_TOPIC, "1", new ReservationConfirmedEvent(
                1L, 1L, 1L, 1L, 100_000, LocalDateTime.now()));

        boolean landedOnDlt = DLT_LATCH.await(20, TimeUnit.SECONDS);

        System.out.println("════════ 재시도 → DLT 격리 ════════");
        System.out.println(" 처리 시도 횟수 : " + attempts.get() + " (원본1 + 재시도2 = 3)");
        System.out.println(" DLT 도착       : " + landedOnDlt);
        System.out.println("═══════════════════════════════════");

        assertThat(landedOnDlt).as("재시도 소진 후 DLT 도착").isTrue();
        assertThat(attempts.get()).as("총 3회 시도(원본1+재시도2)").isGreaterThanOrEqualTo(3);
    }
}

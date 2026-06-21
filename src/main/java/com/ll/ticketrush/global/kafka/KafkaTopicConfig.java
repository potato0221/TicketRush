package com.ll.ticketrush.global.kafka;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Phase 5 ② — 토픽을 코드로 명시 생성한다.
 *
 * <p>{@code KAFKA_NUM_PARTITIONS} 자동생성에 기대지 않고 {@link NewTopic} 빈을 두면,
 * {@code KafkaAdmin} 이 기동 시 이 토픽을 (없으면) 만들어준다. 파티션 수를 코드에 박아
 * "왜 3개인지"(파티션 키 순서보장 데모)를 문서처럼 남긴다.
 *
 * <ul>
 *   <li><b>partitions(3)</b>: 같은 회차(performanceId)는 같은 파티션으로 모여 순서보장.
 *       파티션이 늘면 병렬 소비량↑ 이지만, "전역 순서"는 포기(파티션 내 순서만 보장).</li>
 *   <li><b>replicas(1)</b>: 단일 노드라 1. 운영은 3 이상으로 내고장성 확보.</li>
 * </ul>
 */
@Configuration
public class KafkaTopicConfig {

    @Bean
    public NewTopic reservationConfirmedTopic(
            @Value("${custom.kafka.reservation-confirmed-topic}") String topic) {
        return TopicBuilder.name(topic)
                .partitions(3)
                .replicas(1)
                .build();
    }

    /**
     * Phase 5 ④ — 죽은 편지함(DLT). 재시도 소진된 실패 레코드가 여기로 격리된다.
     * DeadLetterPublishingRecoverer 가 기본적으로 "원본과 같은 파티션 번호"로 보내므로
     * 원본과 동일한 파티션 수(3)로 만들어 둔다.
     */
    @Bean
    public NewTopic reservationConfirmedDltTopic(
            @Value("${custom.kafka.reservation-confirmed-topic}") String topic) {
        return TopicBuilder.name(topic + ".DLT")
                .partitions(3)
                .replicas(1)
                .build();
    }
}

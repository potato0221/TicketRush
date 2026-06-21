package com.ll.ticketrush.global.kafka;

import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Phase 5 ④ — 컨슈머 처리 실패 대응: 재시도 후 DLT(죽은 편지함) 격리.
 *
 * <p>이 빈 하나만 두면 Spring Boot 가 @KafkaListener 컨테이너 팩토리에 자동 연결한다
 * (단일 {@code CommonErrorHandler} 빈을 주입).
 *
 * <ul>
 *   <li><b>FixedBackOff(1000, 2)</b>: 1초 간격으로 2회 재시도(원본 1 + 재시도 2 = 총 3회).
 *       일시적 장애(순간 DB 끊김 등)는 재시도로 자연 복구된다.</li>
 *   <li><b>DeadLetterPublishingRecoverer</b>: 재시도 소진 후에도 실패하면 원본 레코드를
 *       {@code <원본토픽>.DLT} 로 발행하고 원본은 넘어간다 →
 *       (1) 독성 메시지가 파티션을 영구히 막지 않고 (2) 실패가 유실되지 않고 한곳에 모인다.</li>
 * </ul>
 *
 * <p>역직렬화 실패(독성 JSON)도 ErrorHandlingDeserializer 와 협력해 같은 경로로 DLT 로 간다.
 */
@Configuration
public class KafkaErrorConfig {

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, Object> kafkaTemplate) {
        // 목적지를 명시: <원본토픽>.DLT 의 파티션 0 으로 고정.
        //   기본값은 "원본과 같은 파티션 번호"라, 원본 파티션 번호 >= DLT 파티션 수면
        //   "non-existent partition" 으로 빗나간다 → 항상 존재하는 파티션 0 으로 보내 안전하게.
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                kafkaTemplate,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", 0));
        FixedBackOff backOff = new FixedBackOff(1000L, 2L);   // 1s 간격, 2회 재시도
        return new DefaultErrorHandler(recoverer, backOff);
    }
}

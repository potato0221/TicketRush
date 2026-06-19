package com.ll.ticketrush.global.app;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * application.yml 의 custom.* 설정을 "타입 안전"하게 매핑한다.
 * static 전역 설정(AppConfig) 대신 record + 생성자 주입을 쓴다 → 초기화 순서 NPE 원천 차단, 테스트 용이.
 *
 * 사용 예:
 *   @RequiredArgsConstructor
 *   class ReservationService {
 *       private final CustomProperties props;
 *       long holdSec() { return props.reservation().holdTimeoutSeconds(); }
 *   }
 *
 * (Redis/Kafka 설정 그룹은 해당 Phase 에서 여기에 추가한다.)
 */
@ConfigurationProperties(prefix = "custom")
public record CustomProperties(
        Reservation reservation,
        Redis redis            // Phase 3 에서 추가
) {
    /** 예매 정책 설정 */
    public record Reservation(
            /** 좌석 HOLD(임시 점유) 유효시간(초). 이 시간 내 미결제 시 좌석 회수 대상. */
            long holdTimeoutSeconds
    ) {}

    /** Phase 3 — Redis 관련 설정 */
    public record Redis(
            Lock lock
    ) {
        /** 분산락 정책. application.yml 의 custom.redis.lock.* 와 매핑. */
        public record Lock(
                /** (직접구현) 락 점유 최대 시간(ms) = Redis key TTL. 만료 시 자동 해제 → 데드락 방지. */
                long leaseTimeMs,
                /** 락 획득 대기 최대 시간(ms). 이 시간 안에 못 얻으면 획득 실패. */
                long waitTimeMs,
                /** (직접구현) 락 획득 재시도 간격(ms). */
                long retryIntervalMs,
                /**
                 * (Redisson) watchdog TTL(ms). leaseTime 없이 tryLock 하면 이 값으로 락을 잡고
                 * 이 값의 1/3 마다 자동 연장한다. 실서비스 기본 30000, 테스트는 짧게(1000) 줘서 연장을 관찰.
                 */
                long watchdogTimeoutMs
        ) {}
    }
}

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
        Reservation reservation
) {
    /** 예매 정책 설정 */
    public record Reservation(
            /** 좌석 HOLD(임시 점유) 유효시간(초). 이 시간 내 미결제 시 좌석 회수 대상. */
            long holdTimeoutSeconds
    ) {}
}

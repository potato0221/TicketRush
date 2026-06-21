package com.ll.ticketrush.domain.reservation.event;

import java.time.LocalDateTime;

/**
 * 예매 확정(결제 성공) 사실을 알리는 도메인 이벤트.
 *
 * <p><b>Phase 5 ①</b>: 우선 Spring {@code ApplicationEventPublisher} 로 인메모리 발행한다.
 * 단, 기본 {@code @EventListener} 는 <b>발행 스레드 + 같은 트랜잭션 + 동기</b> 로 실행된다 →
 * "이벤트로 바꿨으니 분리됐다"는 착각을 깨고, 후처리의 지연/롤백전파를 그대로 재현한다.
 *
 * <p><b>Phase 5 ②</b>: 이 record 를 그대로 Kafka 메시지 payload 로 직렬화해 발행한다.
 * {@code performanceId} 를 <b>파티션 키</b>로 써서 "같은 회차의 후처리는 순서 보장"을 얻는다.
 *
 * @param reservationId  확정된 예매 id (멱등 처리·중복 소비 판별의 키)
 * @param memberId       구매자 id (알림 대상)
 * @param performanceId  회차 id (★Kafka 파티션 키 후보 — 회차별 순서보장/집계 단위)
 * @param seatId         좌석 id
 * @param amount         결제 금액 (정산 단위)
 * @param confirmedAt    확정 시각
 */
public record ReservationConfirmedEvent(
        Long reservationId,
        Long memberId,
        Long performanceId,
        Long seatId,
        int amount,
        LocalDateTime confirmedAt
) {
}

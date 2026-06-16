package com.ll.ticketrush.domain.reservation.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 예매(좌석 점유) 요청. Phase 0 은 인증을 뒤로 미뤄 memberId 를 직접 받는다.
 * (Phase 후반에 인증 도입 시 memberId 는 SecurityContext 에서 가져오도록 바꾼다.)
 */
public record ReserveRequest(
        @NotNull Long memberId,
        @NotNull Long seatId
) {
}

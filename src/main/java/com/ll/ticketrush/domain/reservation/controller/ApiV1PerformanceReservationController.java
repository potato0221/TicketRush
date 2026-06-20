package com.ll.ticketrush.domain.reservation.controller;

import com.ll.ticketrush.domain.reservation.dto.ReservationResponse;
import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.domain.reservation.service.ReservationService;
import com.ll.ticketrush.global.msg.Msg;
import com.ll.ticketrush.global.rsData.RsData;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * Phase 4B — 대기열을 통과한 회원만 호출 가능한 "실서비스용" 예매 엔드포인트.
 *
 * <p>{@link com.ll.ticketrush.global.web.AdmissionInterceptor} 가 이 경로에서 입장 자격을 검증한다.
 * (대기열 없이 직접 호출하면 429.) 좌석 점유는 Phase 3 의 Redisson 분산락으로 직렬화.
 *
 * <p>※ Phase 3 의 {@code /api/v1/reservations/concurrent}(lockType 데모)는 그대로 두고, 이쪽이 정식 흐름.
 */
@Tag(name = "Reservation", description = "예매(대기열 통과 필요)")
@RestController
@RequestMapping("/api/v1/performances/{performanceId}/reservations")
@RequiredArgsConstructor
public class ApiV1PerformanceReservationController {

    private final ReservationService reservationService;

    @Operation(summary = "좌석 점유 — 대기열 입장자만(인터셉터 검증). performanceId(경로)+memberId(파라미터)로 자격 확인")
    @PostMapping
    public RsData<ReservationResponse> reserve(@PathVariable Long performanceId,
                                               @RequestParam Long memberId,
                                               @RequestParam Long seatId) {
        Reservation reservation = reservationService.reserveWithRedissonLock(memberId, seatId);
        return RsData.of(Msg.CREATED, ReservationResponse.from(reservation));
    }
}

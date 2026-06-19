package com.ll.ticketrush.domain.reservation.controller;

import com.ll.ticketrush.domain.payment.dto.PaymentResponse;
import com.ll.ticketrush.domain.payment.service.PaymentService;
import com.ll.ticketrush.domain.reservation.dto.ReservationResponse;
import com.ll.ticketrush.domain.reservation.dto.ReserveRequest;
import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.domain.reservation.service.ReservationService;
import com.ll.ticketrush.global.exceptions.GlobalException;
import com.ll.ticketrush.global.msg.Msg;
import com.ll.ticketrush.global.rsData.RsData;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "Reservation", description = "예매(좌석 점유 → 결제)")
@RestController
@RequestMapping("/api/v1/reservations")
@RequiredArgsConstructor
public class ApiV1ReservationController {

    private final ReservationService reservationService;
    private final PaymentService paymentService;

    @Operation(summary = "좌석 점유(HOLD) — Phase 0 동시성 미고려 버전")
    @PostMapping
    public RsData<ReservationResponse> reserve(@Valid @RequestBody ReserveRequest req) {
        Reservation reservation = reservationService.reserve(req.memberId(), req.seatId());
        return RsData.of(Msg.CREATED, ReservationResponse.from(reservation));
    }

    @Operation(summary = "좌석 점유 — 락 방식 선택(멀티 인스턴스 검증용). lockType=redisson|distributed|local|pessimistic")
    @PostMapping("/concurrent")
    public RsData<ReservationResponse> reserveConcurrent(
            @Valid @RequestBody ReserveRequest req,
            @RequestParam(defaultValue = "redisson") String lockType) {
        Reservation reservation = switch (lockType) {
            case "redisson"    -> reservationService.reserveWithRedissonLock(req.memberId(), req.seatId());
            case "distributed" -> reservationService.reserveWithDistributedLock(req.memberId(), req.seatId());
            case "local"       -> reservationService.reserveWithLocalLock(req.memberId(), req.seatId());
            case "pessimistic" -> reservationService.reserve(req.memberId(), req.seatId());
            default -> throw GlobalException.badRequest("알 수 없는 lockType: " + lockType);
        };
        return RsData.of(Msg.CREATED, ReservationResponse.from(reservation));
    }

    @Operation(summary = "결제(모의 PG) — HOLD 예매를 확정(CONFIRMED)")
    @PostMapping("/{reservationId}/payment")
    public RsData<PaymentResponse> pay(@PathVariable Long reservationId) {
        return RsData.success(PaymentResponse.from(paymentService.pay(reservationId)));
    }

    @Operation(summary = "내 예매 목록")
    @GetMapping
    public RsData<List<ReservationResponse>> myReservations(@RequestParam Long memberId) {
        List<ReservationResponse> data = reservationService.findByMember(memberId).stream()
                .map(ReservationResponse::from)
                .toList();
        return RsData.success(data);
    }

    @Operation(summary = "예매 상세")
    @GetMapping("/{reservationId}")
    public RsData<ReservationResponse> detail(@PathVariable Long reservationId) {
        return RsData.success(ReservationResponse.from(reservationService.findById(reservationId)));
    }
}

package com.ll.ticketrush.domain.seat.controller;

import com.ll.ticketrush.domain.seat.dto.SeatResponse;
import com.ll.ticketrush.domain.seat.service.SeatService;
import com.ll.ticketrush.global.rsData.RsData;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Seat", description = "회차별 좌석 조회")
@RestController
@RequestMapping("/api/v1/performances/{performanceId}/seats")
@RequiredArgsConstructor
public class ApiV1SeatController {

    private final SeatService seatService;

    @Operation(summary = "회차 좌석 전체 조회")
    @GetMapping
    public RsData<List<SeatResponse>> list(@PathVariable Long performanceId) {
        List<SeatResponse> data = seatService.findByPerformance(performanceId).stream()
                .map(SeatResponse::from)
                .toList();
        return RsData.success(data);
    }

    @Operation(summary = "회차 잔여 좌석 수")
    @GetMapping("/available-count")
    public RsData<Long> availableCount(@PathVariable Long performanceId) {
        return RsData.success(seatService.countAvailable(performanceId));
    }
}

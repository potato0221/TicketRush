package com.ll.ticketrush.domain.concert.concert.controller;

import com.ll.ticketrush.domain.concert.concert.dto.ConcertResponse;
import com.ll.ticketrush.domain.concert.concert.service.ConcertService;
import com.ll.ticketrush.domain.concert.performance.dto.PerformanceResponse;
import com.ll.ticketrush.global.rsData.RsData;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Concert", description = "공연/회차 조회")
@RestController
@RequestMapping("/api/v1/concerts")
@RequiredArgsConstructor
public class ApiV1ConcertController {

    private final ConcertService concertService;

    @Operation(summary = "공연 목록")
    @GetMapping
    public RsData<List<ConcertResponse>> list() {
        List<ConcertResponse> data = concertService.findAll().stream()
                .map(ConcertResponse::from)
                .toList();
        return RsData.success(data);
    }

    @Operation(summary = "공연의 회차 목록")
    @GetMapping("/{concertId}/performances")
    public RsData<List<PerformanceResponse>> performances(@PathVariable Long concertId) {
        List<PerformanceResponse> data = concertService.findPerformances(concertId).stream()
                .map(PerformanceResponse::from)
                .toList();
        return RsData.success(data);
    }
}

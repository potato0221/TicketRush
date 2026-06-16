package com.ll.ticketrush.domain.concert.performance.dto;

import com.ll.ticketrush.domain.concert.performance.entity.Performance;

import java.time.LocalDateTime;

public record PerformanceResponse(
        Long id,
        Long concertId,
        String concertTitle,
        LocalDateTime startAt,
        String venue,
        LocalDateTime openAt
) {
    public static PerformanceResponse from(Performance p) {
        return new PerformanceResponse(
                p.getId(),
                p.getConcert().getId(),
                p.getConcert().getTitle(),
                p.getStartAt(),
                p.getVenue(),
                p.getOpenAt()
        );
    }
}

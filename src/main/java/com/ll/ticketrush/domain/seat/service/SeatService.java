package com.ll.ticketrush.domain.seat.service;

import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatStatus;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SeatService {

    private final SeatRepository seatRepository;

    /** 회차의 전체 좌석 (구역/열/번호 순) */
    public List<Seat> findByPerformance(Long performanceId) {
        return seatRepository.findByPerformanceIdOrderBySectionAscRowNoAscSeatNoAsc(performanceId);
    }

    /** 회차의 잔여(예매가능) 좌석 수 — Phase 4 에서 캐싱 대상이 된다. */
    public long countAvailable(Long performanceId) {
        return seatRepository.countByPerformanceIdAndStatus(performanceId, SeatStatus.AVAILABLE);
    }
}

package com.ll.ticketrush.domain.seat.repository;

import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SeatRepository extends JpaRepository<Seat, Long> {

    List<Seat> findByPerformanceIdOrderBySectionAscRowNoAscSeatNoAsc(Long performanceId);

    List<Seat> findByPerformanceIdAndStatus(Long performanceId, SeatStatus status);

    long countByPerformanceIdAndStatus(Long performanceId, SeatStatus status);

    // Phase 2 에서 비관락 조회 메서드(@Lock PESSIMISTIC_WRITE)를 여기에 추가한다.
}

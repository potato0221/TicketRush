package com.ll.ticketrush.domain.seat.repository;

import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface SeatRepository extends JpaRepository<Seat, Long> {

    List<Seat> findByPerformanceIdOrderBySectionAscRowNoAscSeatNoAsc(Long performanceId);

    List<Seat> findByPerformanceIdAndStatus(Long performanceId, SeatStatus status);

    long countByPerformanceIdAndStatus(Long performanceId, SeatStatus status);

    /**
     * Phase 2 — 비관적 락(PESSIMISTIC_WRITE).
     * 이 조회는 DB 에서 {@code SELECT ... FOR UPDATE} 로 나가 해당 좌석 행에 쓰기 잠금을 건다.
     * 다른 트랜잭션이 같은 행을 이 방식으로 잡으려 하면, 락 보유 트랜잭션이 끝날 때까지 "대기"한다.
     * → 좌석 점유가 직렬화되어 read-modify-write race 가 사라진다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Seat s where s.id = :id")
    Optional<Seat> findByIdForUpdate(@Param("id") Long id);
}

package com.ll.ticketrush.domain.reservation.repository;

import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.domain.reservation.entity.ReservationStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

    List<Reservation> findByMemberId(Long memberId);

    /** 특정 좌석에 대한 예매 건수 — Phase 1 오버셀 검증에 사용 (CANCELED 제외). */
    long countBySeatIdAndStatusNot(Long seatId, ReservationStatus status);

    long countBySeatId(Long seatId);
}

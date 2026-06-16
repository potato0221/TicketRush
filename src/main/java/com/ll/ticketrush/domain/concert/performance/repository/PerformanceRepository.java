package com.ll.ticketrush.domain.concert.performance.repository;

import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface PerformanceRepository extends JpaRepository<Performance, Long> {

    // concert 를 fetch join: OIV(open-in-view) 를 꺼둔 상태라 컨트롤러 DTO 변환 시
    // concert.title 같은 지연로딩 필드를 안전하게 읽기 위함.
    @Query("select p from Performance p join fetch p.concert where p.concert.id = :concertId")
    List<Performance> findByConcertId(@Param("concertId") Long concertId);
}

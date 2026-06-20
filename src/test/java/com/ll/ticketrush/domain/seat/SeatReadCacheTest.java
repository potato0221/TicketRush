package com.ll.ticketrush.domain.seat;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import com.ll.ticketrush.domain.concert.concert.repository.ConcertRepository;
import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import com.ll.ticketrush.domain.concert.performance.repository.PerformanceRepository;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatGrade;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import com.ll.ticketrush.domain.seat.service.SeatService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 4 ① — "캐시 없이 = 매 조회가 DB 직격" 을 박제한다.
 *
 * <p>좌석맵 조회({@link SeatService#findByPerformance})는 변하지 않는 데이터를 반복해서 읽는다.
 * 그런데 캐시가 없으면 <b>읽기 N번 = DB SELECT N번</b> 으로 선형 증가한다.
 * 실서비스에선 예매 오픈 순간 수만 명이 같은 좌석맵을 새로고침 → 수만 쿼리가 한 DB로 몰린다(thundering herd).
 *
 * <p>이 테스트는 Hibernate {@link Statistics} 로 실제 JDBC 쿼리 수를 세서 그 선형성을 못박는다.
 * Phase 4 ②(@Cacheable) 도입 후엔 같은 시나리오에서 쿼리 수가 1로 떨어지는 것으로 대조한다.
 */
@SpringBootTest
class SeatReadCacheTest {

    @Autowired SeatService seatService;
    @Autowired ConcertRepository concertRepository;
    @Autowired PerformanceRepository performanceRepository;
    @Autowired SeatRepository seatRepository;
    @Autowired EntityManagerFactory emf;

    private static final int SEAT_COUNT = 100;
    private static final int READS = 30;   // 같은 좌석맵을 30번 조회(= 사용자 30번 새로고침)

    private Long performanceId;

    @BeforeEach
    void setUp() {
        Concert concert = concertRepository.save(Concert.builder()
                .title("캐시 테스트 공연").artist("tester").build());
        Performance performance = performanceRepository.save(Performance.builder()
                .concert(concert).venue("테스트홀")
                .startAt(LocalDateTime.now().plusDays(1))
                .openAt(LocalDateTime.now())
                .build());
        for (int i = 1; i <= SEAT_COUNT; i++) {
            seatRepository.save(Seat.builder()
                    .performance(performance)
                    .section("A").rowNo((i - 1) / 10 + 1).seatNo((i - 1) % 10 + 1)
                    .grade(SeatGrade.VIP).price(100_000)
                    .build());
        }
        performanceId = performance.getId();
    }

    @Test
    @DisplayName("캐시 없음 — 좌석맵을 30번 조회하면 DB SELECT 도 30번(선형 직격)")
    void noCache_everyReadHitsDb() {
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();   // 셋업(시드) 쿼리는 빼고, 순수 조회만 센다

        for (int i = 0; i < READS; i++) {
            seatService.findByPerformance(performanceId);
        }

        long queryCount = stats.getPrepareStatementCount();   // 실제로 DB 로 나간 JDBC 문장 수
        System.out.println("════════ 캐시 없이 좌석맵 조회 ════════");
        System.out.println(" 조회 횟수      : " + READS);
        System.out.println(" 실제 DB 쿼리 수: " + queryCount + "   (캐시 있으면 1 이어야 함)");
        System.out.println("═════════════════════════════════════");

        assertThat(queryCount)
                .as("캐시가 없으니 조회 1번당 DB SELECT 1번 — 선형으로 DB 를 때린다(오픈 순간 thundering herd)")
                .isEqualTo(READS);
    }
}

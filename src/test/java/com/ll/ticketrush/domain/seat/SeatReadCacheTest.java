package com.ll.ticketrush.domain.seat;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import com.ll.ticketrush.domain.concert.concert.repository.ConcertRepository;
import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import com.ll.ticketrush.domain.concert.performance.repository.PerformanceRepository;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatGrade;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import com.ll.ticketrush.domain.seat.service.SeatService;
import com.ll.ticketrush.global.redis.CacheConfig;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;

import java.time.LocalDateTime;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 4 ①→② — 좌석맵 조회의 DB 직격을, Redis 캐싱으로 1회로 줄인다.
 *
 * <ul>
 *   <li>① 캐시 없이(repo 직접): 조회 N번 = DB SELECT N번 (선형 직격, thundering herd 의 축소판)</li>
 *   <li>② 캐싱(@Cacheable): 조회 N번 = DB SELECT 1번 (첫 miss 만 DB, 나머지는 Redis 히트)</li>
 * </ul>
 *
 * <p>★실제 Redis 필요 (docker compose up -d redis). 직전 실행의 캐시가 남으면 첫 조회가 히트되므로
 * {@code @BeforeEach} 에서 캐시를 비운다.
 */
@SpringBootTest
class SeatReadCacheTest {

    @Autowired SeatService seatService;
    @Autowired ConcertRepository concertRepository;
    @Autowired PerformanceRepository performanceRepository;
    @Autowired SeatRepository seatRepository;
    @Autowired EntityManagerFactory emf;
    @Autowired CacheManager cacheManager;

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

        // 직전 실행 잔여 캐시 제거 → 첫 조회가 확실히 miss(DB) 되도록
        Objects.requireNonNull(cacheManager.getCache(CacheConfig.SEAT_MAP)).clear();
        Objects.requireNonNull(cacheManager.getCache(CacheConfig.AVAILABLE_COUNT)).clear();
    }

    @Test
    @DisplayName("① 캐시 없이(repo 직접) — 좌석맵 30번 조회 = DB SELECT 30번(선형 직격)")
    void noCache_everyReadHitsDb() {
        Statistics stats = statistics();
        stats.clear();

        for (int i = 0; i < READS; i++) {
            seatRepository.findByPerformanceIdOrderBySectionAscRowNoAscSeatNoAsc(performanceId);
        }

        long queryCount = stats.getPrepareStatementCount();
        print("캐시 없이(repo 직접)", queryCount);
        assertThat(queryCount)
                .as("캐시가 없으니 조회 1번당 DB SELECT 1번 — 선형으로 DB 를 때린다")
                .isEqualTo(READS);
    }

    @Test
    @DisplayName("② 캐싱(@Cacheable) — 좌석맵 30번 조회 = DB SELECT 1번(첫 miss 만)")
    void withCache_readsHitDbOnce() {
        Statistics stats = statistics();
        stats.clear();

        for (int i = 0; i < READS; i++) {
            seatService.findByPerformance(performanceId);   // 첫 호출만 miss→DB, 이후는 Redis 히트
        }

        long queryCount = stats.getPrepareStatementCount();
        print("캐싱(@Cacheable, Redis)", queryCount);
        assertThat(queryCount)
                .as("첫 호출만 DB, 나머지 29번은 Redis 캐시 히트 → DB 쿼리는 1번")
                .isEqualTo(1);
    }

    private Statistics statistics() {
        return emf.unwrap(SessionFactory.class).getStatistics();
    }

    private void print(String label, long queryCount) {
        System.out.println("════════ " + label + " ════════");
        System.out.println(" 조회 횟수      : " + READS);
        System.out.println(" 실제 DB 쿼리 수: " + queryCount);
        System.out.println("═════════════════════════════════════");
    }
}

package com.ll.ticketrush.domain.seat;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import com.ll.ticketrush.domain.concert.concert.repository.ConcertRepository;
import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import com.ll.ticketrush.domain.concert.performance.repository.PerformanceRepository;
import com.ll.ticketrush.domain.member.entity.Member;
import com.ll.ticketrush.domain.member.repository.MemberRepository;
import com.ll.ticketrush.domain.reservation.service.ReservationService;
import com.ll.ticketrush.domain.seat.dto.SeatResponse;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatGrade;
import com.ll.ticketrush.domain.seat.entity.SeatStatus;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import com.ll.ticketrush.domain.seat.service.SeatService;
import com.ll.ticketrush.global.redis.CacheConfig;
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
 * Phase 4 ④ — {@code @CacheEvict}(커밋 후 무효화)로 ③의 stale 을 잡았음을 검증하는 회귀 가드.
 *
 * <p>③에서는 "점유해도 캐시가 옛값"이었다(stale 박제). 이제 점유 커밋 후 해당 회차 캐시를 비우므로
 * 다음 조회는 miss→DB 로 가 <b>캐시와 DB 가 일치</b>한다.
 *
 * <p>★실제 Redis 필요 (docker compose up -d redis).
 */
@SpringBootTest
class SeatCacheConsistencyTest {

    @Autowired SeatService seatService;
    @Autowired ReservationService reservationService;
    @Autowired ConcertRepository concertRepository;
    @Autowired PerformanceRepository performanceRepository;
    @Autowired SeatRepository seatRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired CacheManager cacheManager;

    private static final int SEAT_COUNT = 10;

    private Long performanceId;
    private Long firstSeatId;
    private Long memberId;

    @BeforeEach
    void setUp() {
        Concert concert = concertRepository.save(Concert.builder()
                .title("정합성 테스트 공연").artist("tester").build());
        Performance performance = performanceRepository.save(Performance.builder()
                .concert(concert).venue("테스트홀")
                .startAt(LocalDateTime.now().plusDays(1))
                .openAt(LocalDateTime.now())
                .build());
        for (int i = 1; i <= SEAT_COUNT; i++) {
            Seat seat = seatRepository.save(Seat.builder()
                    .performance(performance)
                    .section("A").rowNo(1).seatNo(i)
                    .grade(SeatGrade.VIP).price(100_000)
                    .build());
            if (i == 1) firstSeatId = seat.getId();
        }
        performanceId = performance.getId();
        memberId = memberRepository.save(Member.builder()
                .username("buyer").nickname("구매자").build()).getId();

        Objects.requireNonNull(cacheManager.getCache(CacheConfig.SEAT_MAP)).clear();
        Objects.requireNonNull(cacheManager.getCache(CacheConfig.AVAILABLE_COUNT)).clear();
    }

    @Test
    @DisplayName("④ 잔여수 정합성 — 점유 후 캐시 무효화되어 조회가 DB 와 일치(N-1)")
    void availableCount_freshAfterReserve() {
        long before = seatService.countAvailable(performanceId);   // 캐시 채움(=10)
        assertThat(before).isEqualTo(SEAT_COUNT);

        reservationService.reserve(memberId, firstSeatId);          // 점유 → 커밋 후 캐시 evict

        long cached = seatService.countAvailable(performanceId);    // miss→DB → 9
        long dbActual = seatRepository.countByPerformanceIdAndStatus(performanceId, SeatStatus.AVAILABLE);

        System.out.println("════════ 잔여수 정합성 ════════");
        System.out.println(" 조회 값  : " + cached);
        System.out.println(" DB 실제  : " + dbActual);
        System.out.println("═══════════════════════════════");

        assertThat(cached).as("점유 후 캐시가 비워져 신선한 값").isEqualTo(before - 1);
        assertThat(cached).as("캐시와 DB 가 일치(정합성 복구)").isEqualTo(dbActual);
    }

    @Test
    @DisplayName("④ 좌석맵 정합성 — 점유한 좌석이 조회에서 HELD 로 반영된다")
    void seatMap_freshAfterReserve() {
        seatService.findByPerformance(performanceId);               // 캐시 채움(seat#1 = AVAILABLE)

        reservationService.reserve(memberId, firstSeatId);          // seat#1 점유 → 커밋 후 evict

        SeatStatus cachedStatus = seatService.findByPerformance(performanceId).stream()
                .filter(s -> s.id().equals(firstSeatId)).findFirst()
                .map(SeatResponse::status).orElseThrow();
        SeatStatus dbStatus = seatRepository.findById(firstSeatId).orElseThrow().getStatus();

        System.out.println("════════ 좌석맵 정합성 ════════");
        System.out.println(" 조회 속 seat#1 : " + cachedStatus);
        System.out.println(" DB 속 seat#1   : " + dbStatus);
        System.out.println("═══════════════════════════════");

        assertThat(cachedStatus).as("점유가 좌석맵 조회에 반영됨").isEqualTo(SeatStatus.HELD);
        assertThat(cachedStatus).as("캐시와 DB 가 일치").isEqualTo(dbStatus);
    }
}

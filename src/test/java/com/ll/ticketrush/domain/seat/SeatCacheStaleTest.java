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
 * Phase 4 ③ — 캐싱이 만든 새 문제: <b>stale(정합성)</b> 을 박제한다.
 *
 * <p>②에서 "갱신 시 무효화"를 일부러 넣지 않았다. 그래서:
 * <pre>
 *   캐시 채움(잔여=N) → 좌석 점유(DB 잔여=N-1) → 다시 조회 → 여전히 N (캐시가 거짓말)
 * </pre>
 * 빠르지만 틀린 값. 티켓팅에선 "매진인데 남았다고 표시 → 클릭하면 실패"로 이어진다.
 * → ④에서 {@code @CacheEvict} 로 점유 시 캐시를 깨 해결한다.
 *
 * <p>★실제 Redis 필요 (docker compose up -d redis).
 */
@SpringBootTest
class SeatCacheStaleTest {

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
                .title("stale 테스트 공연").artist("tester").build());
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
    @DisplayName("③ 잔여수 stale — 좌석을 점유해도 캐시는 옛 잔여수를 계속 내놓는다")
    void availableCount_isStaleAfterReserve() {
        long before = seatService.countAvailable(performanceId);   // 캐시 채움(=10)
        assertThat(before).isEqualTo(SEAT_COUNT);

        reservationService.reserve(memberId, firstSeatId);          // 좌석 1개 점유 → DB 잔여=9

        long cached = seatService.countAvailable(performanceId);    // 캐시 히트 → 여전히 10
        long dbActual = seatRepository.countByPerformanceIdAndStatus(performanceId, SeatStatus.AVAILABLE);

        System.out.println("════════ 잔여수 stale ════════");
        System.out.println(" 캐시가 주는 값 : " + cached + "   (옛값)");
        System.out.println(" DB 실제 값     : " + dbActual + "   (진실)");
        System.out.println("══════════════════════════════");

        assertThat(cached).as("캐시는 점유 전 옛값(stale) 을 그대로 내놓는다").isEqualTo(before);
        assertThat(dbActual).as("DB 는 1 줄었다(진실)").isEqualTo(before - 1);
        assertThat(cached).as("→ 캐시와 DB 가 어긋남(정합성 깨짐)").isNotEqualTo(dbActual);
    }

    @Test
    @DisplayName("③ 좌석맵 stale — 점유된 좌석이 캐시에선 여전히 AVAILABLE 로 보인다")
    void seatMap_isStaleAfterReserve() {
        seatService.findByPerformance(performanceId);               // 캐시 채움(seat#1 = AVAILABLE)

        reservationService.reserve(memberId, firstSeatId);          // seat#1 점유 → DB=HELD

        SeatStatus cachedStatus = seatService.findByPerformance(performanceId).stream()
                .filter(s -> s.id().equals(firstSeatId)).findFirst()
                .map(SeatResponse::status).orElseThrow();
        SeatStatus dbStatus = seatRepository.findById(firstSeatId).orElseThrow().getStatus();

        System.out.println("════════ 좌석맵 stale ════════");
        System.out.println(" 캐시 속 seat#1 : " + cachedStatus + "   (옛값)");
        System.out.println(" DB 속 seat#1   : " + dbStatus + "   (진실)");
        System.out.println("══════════════════════════════");

        assertThat(cachedStatus).as("캐시 좌석맵은 점유 사실을 모른다").isEqualTo(SeatStatus.AVAILABLE);
        assertThat(dbStatus).as("DB 는 이미 HELD").isEqualTo(SeatStatus.HELD);
    }
}

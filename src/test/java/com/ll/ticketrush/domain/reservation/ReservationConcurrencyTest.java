package com.ll.ticketrush.domain.reservation;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import com.ll.ticketrush.domain.concert.concert.repository.ConcertRepository;
import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import com.ll.ticketrush.domain.concert.performance.repository.PerformanceRepository;
import com.ll.ticketrush.domain.member.entity.Member;
import com.ll.ticketrush.domain.member.repository.MemberRepository;
import com.ll.ticketrush.domain.reservation.repository.ReservationRepository;
import com.ll.ticketrush.domain.reservation.service.ReservationService;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatGrade;
import com.ll.ticketrush.domain.seat.entity.SeatStatus;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongConsumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 동시성 회귀 가드 — 한 좌석에 100명이 동시에 예매해도 "단 1건만 성공" 해야 한다.
 *
 * <ul>
 *   <li>Phase 1: 동시성 제어가 없으면 이 단언이 실패(오버셀)했다. (git 히스토리 참고)</li>
 *   <li>Phase 2: 비관적 락 / 낙관적 락 두 방식 모두 success==1 로 통과.</li>
 *   <li>Phase 3: Redis 분산락도 success==1 로 통과. (★실제 Redis 필요 — docker compose up -d redis)</li>
 * </ul>
 */
@SpringBootTest
class ReservationConcurrencyTest {

    @Autowired ReservationService reservationService;
    @Autowired MemberRepository memberRepository;
    @Autowired ConcertRepository concertRepository;
    @Autowired PerformanceRepository performanceRepository;
    @Autowired SeatRepository seatRepository;
    @Autowired ReservationRepository reservationRepository;

    private static final int CONCURRENCY = 100;

    private Long seatId;
    private final List<Long> memberIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        memberIds.clear();

        Concert concert = concertRepository.save(Concert.builder()
                .title("동시성 테스트 공연").artist("tester").build());
        Performance performance = performanceRepository.save(Performance.builder()
                .concert(concert).venue("테스트홀")
                .startAt(LocalDateTime.now().plusDays(1))
                .openAt(LocalDateTime.now())
                .build());
        Seat seat = seatRepository.save(Seat.builder()   // 모두가 노리는 단 하나의 좌석
                .performance(performance)
                .section("A").rowNo(1).seatNo(1)
                .grade(SeatGrade.VIP).price(100_000)
                .build());
        seatId = seat.getId();

        for (int i = 0; i < CONCURRENCY; i++) {
            Member m = memberRepository.save(Member.builder()
                    .username("user" + i).nickname("유저" + i).build());
            memberIds.add(m.getId());
        }
    }

    @Test
    @DisplayName("비관적 락(FOR UPDATE) — 100명 동시 예매에도 단 1건만 성공")
    void pessimisticLock_preventsOverselling() throws InterruptedException {
        Result r = runConcurrentReserve(memberId -> reservationService.reserve(memberId, seatId));
        printResult("비관적 락(PESSIMISTIC_WRITE)", r);

        assertThat(r.success).as("한 좌석은 한 명에게만").isEqualTo(1);
        assertThat(r.reservationRows).as("예매 row 도 1개").isEqualTo(1);
    }

    @Test
    @DisplayName("낙관적 락(@Version)+재시도 — 100명 동시 예매에도 단 1건만 성공")
    void optimisticLock_preventsOverselling() throws InterruptedException {
        Result r = runConcurrentReserve(memberId -> reservationService.reserveWithOptimisticLock(memberId, seatId));
        printResult("낙관적 락(@Version + retry)", r);

        assertThat(r.success).as("한 좌석은 한 명에게만").isEqualTo(1);
        assertThat(r.reservationRows).as("예매 row 도 1개").isEqualTo(1);
    }

    @Test
    @DisplayName("Redis 분산락(SET NX PX + Lua unlock) — 100명 동시 예매에도 단 1건만 성공")
    void distributedLock_preventsOverselling() throws InterruptedException {
        Result r = runConcurrentReserve(memberId -> reservationService.reserveWithDistributedLock(memberId, seatId));
        printResult("Redis 분산락(직접 구현)", r);

        assertThat(r.success).as("한 좌석은 한 명에게만").isEqualTo(1);
        assertThat(r.reservationRows).as("예매 row 도 1개").isEqualTo(1);
    }

    @Test
    @DisplayName("Redisson RLock(watchdog·재진입·pub/sub) — 100명 동시 예매에도 단 1건만 성공")
    void redissonLock_preventsOverselling() throws InterruptedException {
        Result r = runConcurrentReserve(memberId -> reservationService.reserveWithRedissonLock(memberId, seatId));
        printResult("Redisson RLock", r);

        assertThat(r.success).as("한 좌석은 한 명에게만").isEqualTo(1);
        assertThat(r.reservationRows).as("예매 row 도 1개").isEqualTo(1);
    }

    // ── 동시 예매 실행 헬퍼 (두 테스트가 공유) ─────────────────────────
    private Result runConcurrentReserve(LongConsumer reserveAction) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENCY);
        CountDownLatch ready = new CountDownLatch(CONCURRENCY);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done  = new CountDownLatch(CONCURRENCY);
        AtomicInteger success = new AtomicInteger();
        AtomicInteger failed  = new AtomicInteger();

        for (int i = 0; i < CONCURRENCY; i++) {
            long memberId = memberIds.get(i);
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();                 // 다 같이 출발할 때까지 대기
                    reserveAction.accept(memberId);
                    success.incrementAndGet();
                } catch (Exception e) {
                    failed.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        start.countDown();    // ★ 동시 발사
        done.await();
        pool.shutdown();

        long rows = reservationRepository.countBySeatId(seatId);
        SeatStatus status = seatRepository.findById(seatId).orElseThrow().getStatus();
        return new Result(success.get(), failed.get(), rows, status);
    }

    private void printResult(String label, Result r) {
        System.out.println("════════ " + label + " ════════");
        System.out.println(" 동시 요청 수        : " + CONCURRENCY);
        System.out.println(" 예매 성공(success) : " + r.success);
        System.out.println(" 예매 실패(failed)  : " + r.failed);
        System.out.println(" 이 좌석의 예매 row 수: " + r.reservationRows + "   (1이어야 정상)");
        System.out.println(" 좌석 최종 상태      : " + r.finalStatus);
        System.out.println("═════════════════════════════");
    }

    private record Result(int success, int failed, long reservationRows, SeatStatus finalStatus) {}
}

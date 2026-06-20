package com.ll.ticketrush.domain.reservation;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import com.ll.ticketrush.domain.concert.concert.repository.ConcertRepository;
import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import com.ll.ticketrush.domain.concert.performance.repository.PerformanceRepository;
import com.ll.ticketrush.domain.member.entity.Member;
import com.ll.ticketrush.domain.member.repository.MemberRepository;
import com.ll.ticketrush.domain.reservation.service.ReservationService;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatGrade;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 4B ① — "대기열(입장 제어) 없이 = 동시 진입 무제한" 을 박제한다.
 *
 * <p>오픈 순간 N명이 동시에 예매로 돌진하면, 예매 처리계(락/DB/커넥션풀)에 <b>동시에 들어온 수(peak)</b>가
 * 상한 없이 N까지 치솟는다. 락은 "한 좌석을 1명에게"만 보장할 뿐, "시스템에 동시에 몇 명 들이느냐"는 안 막는다.
 *
 * <p>이 테스트는 예매 임계 진입부의 동시 진입 최대치(peak)를 게이지로 측정해, 대기열이 없으면
 * peak == 요청수 임을 못박는다. Phase 4B ②(대기열 게이트) 도입 후엔 peak ≤ 입장정원으로 떨어진다.
 *
 * <p>★실제 Redis 필요 (reserve 가 커밋 후 캐시 evict → Redis).
 */
@SpringBootTest
class ReservationBurstTest {

    @Autowired ReservationService reservationService;
    @Autowired ConcertRepository concertRepository;
    @Autowired PerformanceRepository performanceRepository;
    @Autowired SeatRepository seatRepository;
    @Autowired MemberRepository memberRepository;

    private static final int USERS = 50;   // 오픈 순간 동시 접속자(테스트 규모; 실제론 수만)

    private final List<Long> seatIds = new ArrayList<>();
    private final List<Long> memberIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        seatIds.clear();
        memberIds.clear();

        Concert concert = concertRepository.save(Concert.builder()
                .title("버스트 테스트 공연").artist("tester").build());
        Performance performance = performanceRepository.save(Performance.builder()
                .concert(concert).venue("테스트홀")
                .startAt(LocalDateTime.now().plusDays(1))
                .openAt(LocalDateTime.now())
                .build());
        for (int i = 1; i <= USERS; i++) {
            Seat seat = seatRepository.save(Seat.builder()   // 각자 다른 좌석(입장 제어 부재만 isolate)
                    .performance(performance)
                    .section("A").rowNo((i - 1) / 10 + 1).seatNo((i - 1) % 10 + 1)
                    .grade(SeatGrade.VIP).price(100_000)
                    .build());
            seatIds.add(seat.getId());
            memberIds.add(memberRepository.save(Member.builder()
                    .username("user" + i).nickname("유저" + i).build()).getId());
        }
    }

    @Test
    @DisplayName("① 대기열 없음 — N명이 동시에 예매 진입(peak == N, 상한 없음)")
    void noQueue_unboundedConcurrency() throws InterruptedException {
        AtomicInteger inFlight = new AtomicInteger();   // 지금 예매 처리계 안에 있는 수
        AtomicInteger peak = new AtomicInteger();       // 관측된 동시 진입 최대치

        ExecutorService pool = Executors.newFixedThreadPool(USERS);
        CountDownLatch ready = new CountDownLatch(USERS);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(USERS);

        for (int i = 0; i < USERS; i++) {
            long memberId = memberIds.get(i);
            long seatId = seatIds.get(i);
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();                       // 다 같이 출발(오픈 순간)
                    int now = inFlight.incrementAndGet();
                    peak.accumulateAndGet(now, Math::max);
                    try {
                        Thread.sleep(20);                // 진입 구간을 살짝 넓혀 동시성 관측 안정화
                        reservationService.reserve(memberId, seatId);
                    } finally {
                        inFlight.decrementAndGet();
                    }
                } catch (Exception ignored) {
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        start.countDown();   // ★ 동시 발사
        done.await();
        pool.shutdown();

        System.out.println("════════ 대기열 없이 예매 버스트 ════════");
        System.out.println(" 동시 접속(요청)     : " + USERS);
        System.out.println(" 동시 진입 최대(peak): " + peak.get() + "   (입장 제어 없으면 == 요청수)");
        System.out.println("═════════════════════════════════════════");

        assertThat(peak.get())
                .as("입장 제어가 없으니 전원이 한꺼번에 예매 처리계로 진입 — 동시성에 상한이 없다")
                .isEqualTo(USERS);
    }
}

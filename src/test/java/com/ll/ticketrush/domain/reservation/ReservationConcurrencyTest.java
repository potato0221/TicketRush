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
 * Phase 1 — 오버셀(중복 예매) 재현.
 *
 * <p>같은 좌석 1개에 100명이 "동시에" 예매를 시도한다.
 * 정답은 "단 1명만 성공" 이지만, Phase 0 의 naive reserve() 는 동시성 제어가 없어
 * 여러 명이 동시에 성공한다(오버셀).
 *
 * <p><b>이 테스트는 Phase 1 에서 "의도적으로 실패"한다.</b> 실패가 곧 버그의 증명이다.
 * Phase 2(DB 락)에서 reserve() 를 고치면 이 테스트가 그대로 초록(통과)이 된다.
 * → 즉 이 테스트는 Phase 1~5 내내 "동시성 회귀 가드" 로 재사용된다.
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
                .concert(concert)
                .venue("테스트홀")
                .startAt(LocalDateTime.now().plusDays(1))
                .openAt(LocalDateTime.now())
                .build());

        // ★ 모두가 노리는 단 하나의 좌석 (AVAILABLE)
        Seat seat = seatRepository.save(Seat.builder()
                .performance(performance)
                .section("A").rowNo(1).seatNo(1)
                .grade(SeatGrade.VIP).price(100_000)
                .build());
        seatId = seat.getId();

        // 동시 요청을 보낼 회원 100명
        for (int i = 0; i < CONCURRENCY; i++) {
            Member m = memberRepository.save(Member.builder()
                    .username("user" + i).nickname("유저" + i).build());
            memberIds.add(m.getId());
        }
    }

    @Test
    @DisplayName("한 좌석에 100명 동시 예매 → 단 1건만 성공해야 한다 (Phase 1: 지금은 실패=오버셀 재현)")
    void overselling_isReproduced() throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENCY);
        CountDownLatch ready = new CountDownLatch(CONCURRENCY); // 모든 스레드 준비 완료 신호
        CountDownLatch start = new CountDownLatch(1);           // 동시 출발 신호
        CountDownLatch done  = new CountDownLatch(CONCURRENCY); // 모두 끝남 신호

        AtomicInteger success = new AtomicInteger();
        AtomicInteger failed  = new AtomicInteger();

        for (int i = 0; i < CONCURRENCY; i++) {
            Long memberId = memberIds.get(i);
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();                              // ← 다 같이 출발할 때까지 대기
                    reservationService.reserve(memberId, seatId);
                    success.incrementAndGet();
                } catch (Exception e) {
                    failed.incrementAndGet();                   // 좌석 점유 실패(SeatNotAvailable 등)
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();        // 100개 스레드가 전부 준비될 때까지
        start.countDown();    // ★ 동시 발사!
        done.await();         // 전부 끝날 때까지
        pool.shutdown();

        long reservationRows = reservationRepository.countBySeatId(seatId);
        var finalStatus = seatRepository.findById(seatId).orElseThrow().getStatus();

        System.out.println("════════ 동시성 결과 ════════");
        System.out.println(" 동시 요청 수        : " + CONCURRENCY);
        System.out.println(" 예매 성공(success) : " + success.get());
        System.out.println(" 예매 실패(failed)  : " + failed.get());
        System.out.println(" 이 좌석의 예매 row 수: " + reservationRows + "   ← 1보다 크면 오버셀!");
        System.out.println(" 좌석 최종 상태      : " + finalStatus);
        System.out.println("═════════════════════════════");

        // 우리가 원하는 정답: 한 좌석은 한 명에게만.
        // Phase 1 에서는 이 단언이 "실패"한다 (success > 1). 그 실패가 버그의 증거다.
        assertThat(success.get())
                .as("한 좌석은 단 한 명에게만 팔려야 한다 (오버셀이면 1보다 큼)")
                .isEqualTo(1);
    }
}

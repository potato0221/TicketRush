package com.ll.ticketrush.domain.payment;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import com.ll.ticketrush.domain.concert.concert.repository.ConcertRepository;
import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import com.ll.ticketrush.domain.concert.performance.repository.PerformanceRepository;
import com.ll.ticketrush.domain.member.entity.Member;
import com.ll.ticketrush.domain.member.repository.MemberRepository;
import com.ll.ticketrush.domain.payment.repository.PaymentRepository;
import com.ll.ticketrush.domain.payment.service.PaymentService;
import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.domain.reservation.entity.ReservationStatus;
import com.ll.ticketrush.domain.reservation.repository.ReservationRepository;
import com.ll.ticketrush.domain.reservation.service.ReservationService;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatGrade;
import com.ll.ticketrush.domain.seat.entity.SeatStatus;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import com.ll.ticketrush.domain.stats.SalesStatListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Phase 5 ② — <b>Kafka 로 후처리를 분리했음을 검증.</b> (①의 {@code ...SyncTest} 를 대체)
 *
 * <p>①에서는 동기 {@code @EventListener} 라 후처리가 {@code pay()} 트랜잭션에 묶여,
 * 후처리 지연이 결제 응답에 합산되고 후처리 예외가 결제를 롤백시켰다.
 * ②에서는 {@code @TransactionalEventListener(AFTER_COMMIT)} → Kafka → {@code @KafkaListener}(별 그룹)로
 * 옮겨, 결제(핵심)와 후처리(비핵심)의 운명이 끊어졌다.
 *
 * <ul>
 *   <li>결제는 후처리를 <b>기다리지 않고</b> 즉시 확정/커밋된다.</li>
 *   <li>실제 후처리(통계 집계)는 Kafka 컨슈머에서 <b>나중에 비동기로</b> 일어난다.</li>
 * </ul>
 *
 * <p>★실제 Redis + Kafka 필요 (docker compose up -d redis kafka).
 */
@SpringBootTest
class ConfirmPostProcessingKafkaTest {

    @Autowired PaymentService paymentService;
    @Autowired ReservationService reservationService;
    @Autowired ConcertRepository concertRepository;
    @Autowired PerformanceRepository performanceRepository;
    @Autowired SeatRepository seatRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired ReservationRepository reservationRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired SalesStatListener salesStatListener;
    @Autowired StringRedisTemplate redis;

    private Long reservationId;
    private Long seatId;

    @BeforeEach
    void setUp() {
        Concert concert = concertRepository.save(Concert.builder()
                .title("Kafka 후처리 공연").artist("tester").build());
        Performance performance = performanceRepository.save(Performance.builder()
                .concert(concert).venue("테스트홀")
                .startAt(LocalDateTime.now().plusDays(1))
                .openAt(LocalDateTime.now().minusMinutes(1))
                .build());
        Seat seat = seatRepository.save(Seat.builder()
                .performance(performance)
                .section("A").rowNo(1).seatNo(1)
                .grade(SeatGrade.VIP).price(100_000)
                .build());
        Member member = memberRepository.save(Member.builder()
                .username("buyer").nickname("구매자").build());

        Reservation hold = reservationService.reserve(member.getId(), seat.getId());
        reservationId = hold.getId();
        seatId = seat.getId();

        // ③ 멱등 가드가 생긴 뒤로는, 이전 테스트 실행이 Redis 에 남긴 멱등키(idem:*:reservationId)가
        // 컨슈머를 "이미 처리함"으로 건너뛰게 만들 수 있다(H2 mem 은 id 리셋, Redis 는 6h 유지).
        // 이 reservationId 의 멱등 기록을 비워 컨슈머가 새로 처리하도록 보장.
        redis.delete(List.of(
                "idem:notification:" + reservationId,
                "idem:settlement:" + reservationId,
                "idem:stats:" + reservationId));
    }

    @Test
    @DisplayName("② 결제는 후처리를 기다리지 않고 즉시 확정/커밋된다(동기 분리)")
    void corePayment_committedImmediately() {
        // pay() 반환 직후 — 후처리가 끝나길 기다리지 않았는데도 핵심은 모두 확정돼 있다.
        paymentService.pay(reservationId);

        Reservation r = reservationRepository.findById(reservationId).orElseThrow();
        SeatStatus seatStatus = seatRepository.findById(seatId).orElseThrow().getStatus();

        assertThat(r.getStatus())
                .as("후처리와 무관하게 결제는 즉시 확정").isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(seatStatus).isEqualTo(SeatStatus.SOLD);
        assertThat(paymentRepository.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("② 후처리(통계)는 Kafka 컨슈머에서 비동기로 일어난다")
    void postProcessing_runsAsyncOnKafkaConsumer() {
        long statBefore = salesStatListener.soldCount();

        paymentService.pay(reservationId);
        // pay() 는 이미 반환됨 = Kafka 로 메시지만 떨궜을 뿐, 통계 집계는 아직 끝나지 않았을 수 있다.

        // 별도 컨슈머가 메시지를 받아 집계할 때까지 "기다려" 관찰한다(비동기의 증거).
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(salesStatListener.soldCount())
                        .as("Kafka 통계 컨슈머가 확정 사건을 비동기로 수신해 집계").isGreaterThan(statBefore));

        System.out.println("════════ 후처리 비동기 분리(Kafka) ════════");
        System.out.println(" pay() 는 후처리를 기다리지 않고 반환했고,");
        System.out.println(" 통계는 별도 컨슈머가 나중에 집계함 (누적=" + salesStatListener.soldCount() + ")");
        System.out.println("══════════════════════════════════════════");
    }
}

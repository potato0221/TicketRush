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
import com.ll.ticketrush.domain.reservation.event.ReservationConfirmedEvent;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;

import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phase 5 ① — <b>동기 후처리의 문제 박제.</b>
 *
 * <p>결제 확정({@code PaymentService.pay}) 후처리(알림/정산/통계)를 Spring {@code @EventListener} 로
 * 발행하지만, 기본 리스너는 <b>발행 스레드 + 같은 트랜잭션 + 동기</b> 로 돈다. 그래서:
 * <ul>
 *   <li><b>롤백 전파</b>: 비핵심 후처리(통계) 한 건이 예외를 던지면 <b>핵심 결제까지 통째로 롤백</b>된다.</li>
 * </ul>
 * 이 테스트가 그 결합을 못 박는다. Phase 5 ② 에서 Kafka 로 끊으면, 같은 시나리오에서도
 * 결제는 살아남아야 한다(그때 이 테스트의 기대를 뒤집어 회귀 가드로 전환).
 */
@SpringBootTest
class ConfirmPostProcessingSyncTest {

    /**
     * "통계 집계 서버 장애"를 흉내내는 테스트 전용 리스너.
     * 기본(동기) {@code @EventListener} 라 예외가 publishEvent → pay() 로 전파되어 트랜잭션을 롤백시킨다.
     * {@link #STATS_BROKEN} 토글로 정상/장애를 한 클래스에서 함께 검증.
     *
     * <p>※ POJO 이벤트는 {@code ApplicationListener<E extends ApplicationEvent>} 인터페이스로는 못 받는다
     *    (제네릭 상한 위반) → 운영 코드와 동일하게 {@code @EventListener} 메서드로 받는다.
     */
    @TestConfiguration
    static class PostProcessTestConfig {
        static final AtomicBoolean STATS_BROKEN = new AtomicBoolean(false);

        @Bean
        BrokenStatsSimulator brokenStatsSimulator() {
            return new BrokenStatsSimulator();
        }

        static class BrokenStatsSimulator {
            @EventListener
            public void on(ReservationConfirmedEvent e) {
                if (STATS_BROKEN.get()) {
                    throw new IllegalStateException("통계 집계 서버 장애!");
                }
            }
        }
    }

    @Autowired PaymentService paymentService;
    @Autowired ReservationService reservationService;
    @Autowired ConcertRepository concertRepository;
    @Autowired PerformanceRepository performanceRepository;
    @Autowired SeatRepository seatRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired ReservationRepository reservationRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired SalesStatListener salesStatListener;

    private Long reservationId;
    private Long seatId;

    @BeforeEach
    void setUp() {
        PostProcessTestConfig.STATS_BROKEN.set(false);

        Concert concert = concertRepository.save(Concert.builder()
                .title("후처리 테스트 공연").artist("tester").build());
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

        // 결제 직전 상태(HOLD)까지 만들어 둔다
        Reservation hold = reservationService.reserve(member.getId(), seat.getId());
        reservationId = hold.getId();
        seatId = seat.getId();
    }

    @Test
    @DisplayName("① 롤백 전파 — 비핵심 후처리(통계) 예외가 핵심 결제까지 롤백시킨다")
    void postProcessingFailure_rollsBackPayment() {
        PostProcessTestConfig.STATS_BROKEN.set(true);   // 통계 서버 장애 시작

        // 후처리가 같은 트랜잭션·동기라 예외가 pay() 밖으로 전파된다
        assertThatThrownBy(() -> paymentService.pay(reservationId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("통계");

        // ★ 문제: "통계 따위"가 실패했는데 결제 전체가 롤백됨
        Reservation r = reservationRepository.findById(reservationId).orElseThrow();
        SeatStatus seatStatus = seatRepository.findById(seatId).orElseThrow().getStatus();

        System.out.println("════════ 동기 후처리 롤백 전파 ════════");
        System.out.println(" 예매 상태 : " + r.getStatus() + "  (기대했던 건 CONFIRMED)");
        System.out.println(" 좌석 상태 : " + seatStatus + "  (기대했던 건 SOLD)");
        System.out.println(" 결제 건수 : " + paymentRepository.count());
        System.out.println(" → 비핵심 후처리 1건이 핵심 결제를 통째로 되돌렸다.");
        System.out.println("═══════════════════════════════════════");

        assertThat(r.getStatus())
                .as("후처리 실패에 휩쓸려 예매가 HOLD 로 롤백됨").isEqualTo(ReservationStatus.HOLD);
        assertThat(seatStatus)
                .as("좌석도 SOLD 못 되고 HELD 로 롤백됨").isEqualTo(SeatStatus.HELD);
        assertThat(paymentRepository.count())
                .as("결제 기록조차 사라짐").isZero();
    }

    @Test
    @DisplayName("정상 경로 — 후처리 정상이면 결제 확정 + 통계 집계까지 동기로 수행된다")
    void happyPath_confirmsAndAggregates() {
        long statBefore = salesStatListener.soldCount();

        paymentService.pay(reservationId);

        Reservation r = reservationRepository.findById(reservationId).orElseThrow();
        SeatStatus seatStatus = seatRepository.findById(seatId).orElseThrow().getStatus();

        assertThat(r.getStatus()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(seatStatus).isEqualTo(SeatStatus.SOLD);
        assertThat(paymentRepository.count()).isEqualTo(1);
        // 후처리가 같은 스레드에서 동기로 끝났으므로 통계도 이미 +1 (= 비동기였다면 아직일 수 있음)
        assertThat(salesStatListener.soldCount())
                .as("동기라 pay() 반환 시점엔 후처리도 이미 완료").isEqualTo(statBefore + 1);
    }
}

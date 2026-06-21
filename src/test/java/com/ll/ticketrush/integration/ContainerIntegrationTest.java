package com.ll.ticketrush.integration;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import com.ll.ticketrush.domain.concert.concert.repository.ConcertRepository;
import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import com.ll.ticketrush.domain.concert.performance.repository.PerformanceRepository;
import com.ll.ticketrush.domain.member.entity.Member;
import com.ll.ticketrush.domain.member.repository.MemberRepository;
import com.ll.ticketrush.domain.payment.service.PaymentService;
import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.domain.reservation.entity.ReservationStatus;
import com.ll.ticketrush.domain.reservation.repository.ReservationRepository;
import com.ll.ticketrush.domain.reservation.service.ReservationService;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatGrade;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import com.ll.ticketrush.domain.stats.SalesStatListener;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Phase 7 — <b>Testcontainers 통합테스트.</b>
 *
 * <p>지금까지의 Kafka/Redis 테스트는 "내가 docker compose 로 띄운 로컬 인프라"에 의존했다(localhost:6379/9092).
 * → CI 서버나 동료 PC 에선 인프라를 따로 띄워야 GREEN("내 PC 에선 됨" 문제).
 *
 * <p>이 테스트는 <b>테스트가 직접 Redis/Kafka 컨테이너를 띄우고</b>, 뜬 컨테이너의 host/port 를
 * {@link DynamicPropertySource} 로 앱에 주입한다 → <b>어디서 돌려도 동일한 환경</b>에서 검증된다(CI-ready).
 *
 * <p>검증 경로(전 Phase 관통): 예매(HOLD) → 결제(CONFIRMED) → Kafka 브리지 발행 →
 * 통계 컨슈머(컨테이너 Kafka)가 비동기 집계. Redisson/StringRedisTemplate 도 같은 컨테이너 Redis 를 본다.
 *
 * <p>★Docker 데몬(Docker Desktop)만 떠 있으면 됨. <b>로컬 redis/kafka 컨테이너는 불필요</b>(테스트가 자체 기동).
 */
@SpringBootTest
@Testcontainers
class ContainerIntegrationTest {

    // @Container static → 클래스당 1회 기동. 테스트가 끝나면 자동 종료/삭제.
    @Container
    static final GenericContainer<?> redis =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    @Container
    static final KafkaContainer kafka =
            new KafkaContainer(DockerImageName.parse("apache/kafka:3.8.0"));

    /**
     * 컨테이너가 뜬 뒤(랜덤 매핑된) host/port 를 스프링 프로퍼티로 주입.
     * spring.data.redis.* 는 StringRedisTemplate 과 Redisson(RedisProperties 재사용) 둘 다에 적용된다.
     */
    @DynamicPropertySource
    static void registerContainerProps(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    @Autowired ReservationService reservationService;
    @Autowired PaymentService paymentService;
    @Autowired ConcertRepository concertRepository;
    @Autowired PerformanceRepository performanceRepository;
    @Autowired SeatRepository seatRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired ReservationRepository reservationRepository;
    @Autowired SalesStatListener salesStatListener;

    @Test
    @DisplayName("Testcontainers — 예매확정 후처리가 컨테이너 Redis+Kafka 스택으로 끝까지 흐른다")
    void confirmFlow_overContainers() {
        // given — 결제 직전(HOLD) 상태
        Concert concert = concertRepository.save(Concert.builder()
                .title("컨테이너 통합 공연").artist("tester").build());
        Performance performance = performanceRepository.save(Performance.builder()
                .concert(concert).venue("테스트홀")
                .startAt(LocalDateTime.now().plusDays(1))
                .openAt(LocalDateTime.now().minusMinutes(1))
                .build());
        Seat seat = seatRepository.save(Seat.builder()
                .performance(performance).section("A").rowNo(1).seatNo(1)
                .grade(SeatGrade.VIP).price(100_000).build());
        Member member = memberRepository.save(Member.builder()
                .username("buyer").nickname("구매자").build());
        Reservation hold = reservationService.reserve(member.getId(), seat.getId());

        long statBefore = salesStatListener.soldCount();

        // when — 결제(확정)
        paymentService.pay(hold.getId());

        // then — 핵심은 즉시 확정
        Reservation confirmed = reservationRepository.findById(hold.getId()).orElseThrow();
        assertThat(confirmed.getStatus()).isEqualTo(ReservationStatus.CONFIRMED);

        // 후처리는 컨테이너 Kafka 컨슈머에서 비동기로 일어난다(끝까지 배선 검증)
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(salesStatListener.soldCount())
                        .as("컨테이너 Kafka 통계 컨슈머가 확정 사건을 비동기 집계")
                        .isGreaterThan(statBefore));
    }
}

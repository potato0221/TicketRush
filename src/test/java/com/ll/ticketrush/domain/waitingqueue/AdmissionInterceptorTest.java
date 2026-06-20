package com.ll.ticketrush.domain.waitingqueue;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import com.ll.ticketrush.domain.concert.concert.repository.ConcertRepository;
import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import com.ll.ticketrush.domain.concert.performance.repository.PerformanceRepository;
import com.ll.ticketrush.domain.member.entity.Member;
import com.ll.ticketrush.domain.member.repository.MemberRepository;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatGrade;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import com.ll.ticketrush.domain.waitingqueue.service.WaitingQueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Phase 4B — 대기열 입장 인터셉터 배선 검증(얇은 통합 테스트).
 * 대기열을 안 거친 예매 호출은 429 로 막히고, 입장(admit) 후엔 통과함을 확인.
 *
 * <p>★실제 Redis 필요.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AdmissionInterceptorTest {

    @Autowired MockMvc mvc;
    @Autowired WaitingQueueService queue;
    @Autowired StringRedisTemplate redis;
    @Autowired ConcertRepository concertRepository;
    @Autowired PerformanceRepository performanceRepository;
    @Autowired SeatRepository seatRepository;
    @Autowired MemberRepository memberRepository;

    private Long performanceId;
    private Long seatId;
    private Long memberId;

    @BeforeEach
    void setUp() {
        Concert concert = concertRepository.save(Concert.builder()
                .title("인터셉터 테스트 공연").artist("tester").build());
        Performance performance = performanceRepository.save(Performance.builder()
                .concert(concert).venue("테스트홀")
                .startAt(LocalDateTime.now().plusDays(1))
                .openAt(LocalDateTime.now())
                .build());
        Seat seat = seatRepository.save(Seat.builder()
                .performance(performance).section("A").rowNo(1).seatNo(1)
                .grade(SeatGrade.VIP).price(100_000).build());
        Member member = memberRepository.save(Member.builder()
                .username("buyer").nickname("구매자").build());

        performanceId = performance.getId();
        seatId = seat.getId();
        memberId = member.getId();

        redis.delete(List.of("wq:seq:" + performanceId, "wq:wait:" + performanceId, "wq:admitted:" + performanceId));
    }

    @Test
    @DisplayName("대기열 미통과 — 예매 직접 호출은 429 로 거부")
    void reserve_withoutAdmission_rejected() throws Exception {
        mvc.perform(post("/api/v1/performances/{p}/reservations", performanceId)
                        .param("memberId", String.valueOf(memberId))
                        .param("seatId", String.valueOf(seatId)))
                .andExpect(status().is(429))
                .andExpect(jsonPath("$.resultCode").value("429-1"));
    }

    @Test
    @DisplayName("대기열 통과(입장) 후 — 예매 성공(201)")
    void reserve_afterAdmission_succeeds() throws Exception {
        queue.enqueue(performanceId, memberId);
        // 줄 맨 앞 + 자리 있음 → 입장 처리
        org.assertj.core.api.Assertions.assertThat(queue.tryEnter(performanceId, memberId)).isTrue();

        mvc.perform(post("/api/v1/performances/{p}/reservations", performanceId)
                        .param("memberId", String.valueOf(memberId))
                        .param("seatId", String.valueOf(seatId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resultCode").value("201-0"))
                .andExpect(jsonPath("$.data.status").value("HOLD"));
    }
}

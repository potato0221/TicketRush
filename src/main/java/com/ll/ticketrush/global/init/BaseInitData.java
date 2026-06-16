package com.ll.ticketrush.global.init;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import com.ll.ticketrush.domain.concert.concert.repository.ConcertRepository;
import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import com.ll.ticketrush.domain.concert.performance.repository.PerformanceRepository;
import com.ll.ticketrush.domain.member.entity.Member;
import com.ll.ticketrush.domain.member.repository.MemberRepository;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.entity.SeatGrade;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 로컬 개발용 시드 데이터. 앱 기동 시 회원/공연/회차/좌석을 1회 생성한다.
 * (application.yml 의 ddl-auto=create 와 함께 매 기동마다 깨끗하게 재구성)
 */
@Slf4j
@Configuration
@Profile("dev")   // 테스트(test 프로필)에서는 시드 안 함 → 동시성 테스트가 깨끗한 DB 에서 데이터 직접 구성
@RequiredArgsConstructor
public class BaseInitData {

    private final MemberRepository memberRepository;
    private final ConcertRepository concertRepository;
    private final PerformanceRepository performanceRepository;
    private final SeatRepository seatRepository;

    @Bean
    ApplicationRunner initDataRunner() {
        return args -> seed();
    }

    @Transactional
    public void seed() {
        if (memberRepository.count() > 0) {
            log.info("[InitData] 이미 시드됨 — 건너뜀");
            return;
        }

        // 회원: 동시성 테스트에서 여러 명이 한 좌석을 노리는 시나리오용으로 넉넉히 생성
        List<Member> members = new ArrayList<>();
        for (int i = 1; i <= 200; i++) {
            members.add(Member.builder().username("user" + i).nickname("유저" + i).build());
        }
        memberRepository.saveAll(members);

        // 공연 + 회차
        Concert concert = concertRepository.save(Concert.builder()
                .title("IU CONCERT 2026 : The Golden Hour")
                .artist("아이유")
                .posterUrl("https://example.com/poster/iu2026.jpg")
                .build());

        Performance performance = performanceRepository.save(Performance.builder()
                .concert(concert)
                .venue("올림픽공원 KSPO DOME")
                .startAt(LocalDateTime.now().plusDays(30))
                .openAt(LocalDateTime.now())      // 지금 바로 예매 오픈 (로컬 테스트 편의)
                .build());

        // 좌석: 2개 구역 × 5열 × 10석 = 100석
        List<Seat> seats = new ArrayList<>();
        for (String section : List.of("A", "B")) {
            SeatGrade grade = section.equals("A") ? SeatGrade.VIP : SeatGrade.R;
            int price = section.equals("A") ? 165_000 : 132_000;
            for (int row = 1; row <= 5; row++) {
                for (int no = 1; no <= 10; no++) {
                    seats.add(Seat.builder()
                            .performance(performance)
                            .section(section)
                            .rowNo(row)
                            .seatNo(no)
                            .grade(grade)
                            .price(price)
                            .build());
                }
            }
        }
        seatRepository.saveAll(seats);

        log.info("[InitData] 시드 완료 — 회원 {}명, 공연 1개, 회차 1개(id={}), 좌석 {}석",
                members.size(), performance.getId(), seats.size());
    }
}

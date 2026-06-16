package com.ll.ticketrush.domain.reservation.service;

import com.ll.ticketrush.domain.member.entity.Member;
import com.ll.ticketrush.domain.member.repository.MemberRepository;
import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.domain.reservation.entity.ReservationStatus;
import com.ll.ticketrush.domain.reservation.repository.ReservationRepository;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import com.ll.ticketrush.global.app.CustomProperties;
import com.ll.ticketrush.global.exceptions.GlobalException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 예매(좌석 점유) 서비스.
 *
 * <p><b>Phase 0 — naive 구현(동시성 미고려)</b><br>
 * reserve() 는 "좌석이 AVAILABLE 인지 검사 → HELD 로 변경" 을 순차로 한다(check-then-act).
 * 단일 요청에서는 완벽하지만, 동시 요청이 오면 둘 다 검사를 통과해 한 좌석이 두 명에게 점유된다(오버셀).
 * 이 갭을 Phase 1 에서 동시성 테스트로 재현하고, Phase 2(DB 락)·Phase 3(분산락)에서 막는다.
 */
@Service
@RequiredArgsConstructor
public class ReservationService {

    private final MemberRepository memberRepository;
    private final SeatRepository seatRepository;
    private final ReservationRepository reservationRepository;
    private final CustomProperties props;

    /**
     * 좌석 점유(HOLD). ★Phase 0 동시성 미고려 버전.
     */
    @Transactional
    public Reservation reserve(Long memberId, Long seatId) {
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> GlobalException.notFound("회원을 찾을 수 없습니다: " + memberId));
        Seat seat = seatRepository.findById(seatId)
                .orElseThrow(() -> GlobalException.notFound("좌석을 찾을 수 없습니다: " + seatId));

        // ── ⚠️ 동시성 충돌 지점: 아래 검사(isAvailable)와 변경(HELD) 사이의 갭 ──
        seat.hold();   // AVAILABLE 이 아니면 SeatNotAvailable 예외, 맞으면 HELD 로 변경

        LocalDateTime expiresAt = LocalDateTime.now()
                .plusSeconds(props.reservation().holdTimeoutSeconds());

        Reservation reservation = Reservation.builder()
                .member(member)
                .seat(seat)
                .status(ReservationStatus.HOLD)
                .expiresAt(expiresAt)
                .build();

        return reservationRepository.save(reservation);
    }

    @Transactional(readOnly = true)
    public Reservation findById(Long reservationId) {
        return reservationRepository.findById(reservationId)
                .orElseThrow(() -> GlobalException.notFound("예매를 찾을 수 없습니다: " + reservationId));
    }

    @Transactional(readOnly = true)
    public List<Reservation> findByMember(Long memberId) {
        return reservationRepository.findByMemberId(memberId);
    }
}

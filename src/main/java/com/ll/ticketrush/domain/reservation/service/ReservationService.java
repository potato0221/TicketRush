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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 예매(좌석 점유) 서비스. 동일한 "좌석 점유"를 두 가지 동시성 제어 방식으로 제공한다.
 *
 * <ul>
 *   <li>{@link #reserve} — 비관적 락(PESSIMISTIC_WRITE): 미리 행을 잠가 직렬화</li>
 *   <li>{@link #reserveWithOptimisticLock} — 낙관적 락(@Version)+재시도: 일단 진행, 충돌 시 재시도</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class ReservationService {

    private final MemberRepository memberRepository;
    private final SeatRepository seatRepository;
    private final ReservationRepository reservationRepository;
    private final CustomProperties props;

    /**
     * 자기 자신(프록시)을 지연 주입.
     * 낙관적 락 재시도 시 "매 시도마다 새 트랜잭션"이 필요한데, 같은 빈 내부의 직접 호출은
     * @Transactional 프록시를 타지 않아 새 트랜잭션이 안 열린다. → self 프록시 경유로 우회.
     */
    private final ObjectProvider<ReservationService> self;

    private static final int MAX_OPTIMISTIC_RETRY = 3;

    // ─────────────────────────────────────────────────────────────
    // Phase 2a — 비관적 락 (PESSIMISTIC_WRITE)
    // ─────────────────────────────────────────────────────────────

    /**
     * 좌석 점유(HOLD). ★비관적 락 버전.
     * findByIdForUpdate 가 좌석 행에 {@code SELECT ... FOR UPDATE} 로 쓰기 잠금을 건다.
     * 같은 좌석을 노리는 다른 트랜잭션은 대기 → 점유가 직렬화된다.
     */
    @Transactional
    public Reservation reserve(Long memberId, Long seatId) {
        Member member = findMember(memberId);
        // 🔒 좌석 행에 쓰기 잠금을 걸고 조회 (동시 접근 직렬화)
        Seat seat = seatRepository.findByIdForUpdate(seatId)
                .orElseThrow(() -> GlobalException.notFound("좌석을 찾을 수 없습니다: " + seatId));

        seat.hold();   // 락을 잡은 상태라 검사→변경 사이에 끼어들 틈이 없다
        return saveHoldReservation(member, seat);
    }

    // ─────────────────────────────────────────────────────────────
    // Phase 2b — 낙관적 락 (@Version) + 재시도
    // ─────────────────────────────────────────────────────────────

    /**
     * 좌석 점유(HOLD). ★낙관적 락 버전.
     * 락을 미리 걸지 않고 진행하다가, 커밋 시 버전 충돌이 나면 새 트랜잭션으로 재시도한다.
     * 재시도해도 좌석이 이미 HELD 면 seatNotAvailable 로 정상 실패한다.
     */
    public Reservation reserveWithOptimisticLock(Long memberId, Long seatId) {
        int attempt = 0;
        while (true) {
            try {
                return self.getObject().reserveOptimisticOnce(memberId, seatId);
            } catch (ObjectOptimisticLockingFailureException e) {
                // 다른 트랜잭션이 먼저 좌석 버전을 올림 → 충돌
                if (++attempt >= MAX_OPTIMISTIC_RETRY) {
                    // 재시도 한도 초과 → 사실상 좌석이 남에게 넘어간 것
                    throw GlobalException.seatNotAvailable();
                }
                // 루프 → 새 트랜잭션으로 좌석을 다시 읽어 재시도
            }
        }
    }

    /** 낙관적 락 1회 시도 (새 트랜잭션 단위). 락 없이 일반 조회 → 커밋 시 @Version 으로 충돌 검사. */
    @Transactional
    public Reservation reserveOptimisticOnce(Long memberId, Long seatId) {
        Member member = findMember(memberId);
        Seat seat = seatRepository.findById(seatId)   // 락 없이 일반 조회
                .orElseThrow(() -> GlobalException.notFound("좌석을 찾을 수 없습니다: " + seatId));

        seat.hold();   // 충돌 검사는 커밋 시점에 version 비교로 일어난다
        return saveHoldReservation(member, seat);
    }

    // ─────────────────────────────────────────────────────────────
    // 공통
    // ─────────────────────────────────────────────────────────────

    private Member findMember(Long memberId) {
        return memberRepository.findById(memberId)
                .orElseThrow(() -> GlobalException.notFound("회원을 찾을 수 없습니다: " + memberId));
    }

    private Reservation saveHoldReservation(Member member, Seat seat) {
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

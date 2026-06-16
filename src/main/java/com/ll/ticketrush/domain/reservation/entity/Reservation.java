package com.ll.ticketrush.domain.reservation.entity;

import com.ll.ticketrush.domain.member.entity.Member;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.global.exceptions.CodeMsg;
import com.ll.ticketrush.global.exceptions.GlobalException;
import com.ll.ticketrush.global.jpa.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 예매. 회원이 좌석 하나를 점유(HOLD)했다가 결제하면 확정(CONFIRMED)된다.
 *
 * <p><b>Phase 0 의도적 설계</b>: seat_id 에 유니크 제약을 두지 않는다.
 * → Phase 1 에서 "한 좌석에 active 예매 2건"(오버셀)을 실제로 만들어 재현하기 위함.
 * Phase 2 에서 락을 건 뒤, 마지막 방어선으로 유니크 제약을 추가한다.
 */
@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class Reservation extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private Member member;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private Seat seat;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private ReservationStatus status = ReservationStatus.HOLD;

    /** HOLD 만료 시각. 이 시각 이후 미결제면 회수 대상. */
    @Column(nullable = false)
    private LocalDateTime expiresAt;

    public boolean isExpired(LocalDateTime now) {
        return status == ReservationStatus.HOLD && now.isAfter(expiresAt);
    }

    /** 결제 확정. HOLD 상태가 아니면 예외. */
    public void confirm(LocalDateTime now) {
        if (status == ReservationStatus.CONFIRMED) {
            throw new GlobalException(CodeMsg.ALREADY_PAID);
        }
        if (status != ReservationStatus.HOLD || isExpired(now)) {
            throw new GlobalException(CodeMsg.RESERVATION_EXPIRED);
        }
        this.status = ReservationStatus.CONFIRMED;
    }

    public void cancel() {
        this.status = ReservationStatus.CANCELED;
    }
}

package com.ll.ticketrush.domain.seat.entity;

import com.ll.ticketrush.domain.concert.performance.entity.Performance;
import com.ll.ticketrush.global.exceptions.GlobalException;
import com.ll.ticketrush.global.jpa.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 좌석. 선착순 예매의 "한정 자원". 좌석 1개 = 예매 1건이라 동시성 충돌이 눈에 명확히 보인다.
 *
 * <p><b>Phase 0 의 의도적 naive 설계</b>: 아래 hold()/markSold() 는 "단일 요청"만 가정한다.
 * 동시 요청이 오면 두 요청 모두 isAvailable()==true 를 통과해 둘 다 HELD 로 바꾼다(오버셀).
 * 이 갭(read-modify-write)을 Phase 1 에서 테스트로 재현하고, Phase 2~3 에서 락으로 막는다.
 *
 * <p>@Version(낙관락)은 Phase 2 에서 추가한다.
 */
@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class Seat extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private Performance performance;

    /** 구역 (예: "A", "B", "FLOOR") */
    @Column(nullable = false)
    private String section;

    /** 열 번호 */
    @Column(nullable = false)
    private int rowNo;

    /** 좌석 번호 */
    @Column(nullable = false)
    private int seatNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SeatGrade grade;

    /** 가격 (원) */
    @Column(nullable = false)
    private int price;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private SeatStatus status = SeatStatus.AVAILABLE;

    /**
     * Phase 2 — 낙관적 락 버전.
     * 이 행이 수정될 때마다 +1. 커밋 시 {@code UPDATE ... WHERE id=? AND version=?} 로
     * "내가 읽은 뒤 아무도 안 바꿨나"를 검사 → 바뀌었으면 0건 업데이트 → OptimisticLockException.
     * (비관적 락 경로에서는 FOR UPDATE 로 이미 직렬화돼 충돌이 안 나므로 무해하게 공존.)
     */
    @Version
    private Long version;

    public boolean isAvailable() {
        return status == SeatStatus.AVAILABLE;
    }

    /** 임시 점유(HOLD). 가용 상태가 아니면 예외. */
    public void hold() {
        if (!isAvailable()) {
            throw GlobalException.seatNotAvailable();
        }
        this.status = SeatStatus.HELD;
    }

    /** 판매 확정(SOLD). */
    public void markSold() {
        this.status = SeatStatus.SOLD;
    }

    /** 점유 해제(HOLD 만료 등) → 다시 예매 가능. */
    public void release() {
        this.status = SeatStatus.AVAILABLE;
    }
}

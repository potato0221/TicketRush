package com.ll.ticketrush.domain.payment.entity;

import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.global.jpa.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 결제. 예매 1건당 결제 1건(1:1). Phase 0 은 모의 PG(즉시 PAID 처리).
 * (Phase 5 에서 결제 후처리 - 알림/정산 - 를 Kafka 이벤트로 분리한다.)
 */
@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class Payment extends BaseEntity {

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    private Reservation reservation;

    /** 결제 금액(원) */
    @Column(nullable = false)
    private int amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private PaymentStatus status = PaymentStatus.PENDING;

    /** 모의 PG 거래 ID */
    private String pgTxId;

    public void markPaid(String pgTxId) {
        this.status = PaymentStatus.PAID;
        this.pgTxId = pgTxId;
    }

    public void markFailed() {
        this.status = PaymentStatus.FAILED;
    }
}

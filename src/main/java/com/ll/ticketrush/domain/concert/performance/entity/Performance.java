package com.ll.ticketrush.domain.concert.performance.entity;

import com.ll.ticketrush.domain.concert.concert.entity.Concert;
import com.ll.ticketrush.global.jpa.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 회차(공연 일시). 선착순 예매의 단위.
 * openAt(예매 오픈 시각)이 "선착순 트래픽 폭주"의 트리거가 된다.
 */
@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class Performance extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private Concert concert;

    /** 공연 시작 일시 */
    @Column(nullable = false)
    private LocalDateTime startAt;

    /** 공연장 */
    private String venue;

    /** 예매 오픈 시각 (이 순간 트래픽이 몰린다 → Phase 4 대기열의 이유) */
    @Column(nullable = false)
    private LocalDateTime openAt;
}

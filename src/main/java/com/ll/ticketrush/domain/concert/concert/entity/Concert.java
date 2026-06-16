package com.ll.ticketrush.domain.concert.concert.entity;

import com.ll.ticketrush.global.jpa.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 공연(콘서트). 하나의 공연은 여러 회차(Performance)를 가진다.
 */
@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class Concert extends BaseEntity {

    @Column(nullable = false)
    private String title;

    private String artist;

    private String posterUrl;
}

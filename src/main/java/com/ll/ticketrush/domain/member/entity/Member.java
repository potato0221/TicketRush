package com.ll.ticketrush.domain.member.entity;

import com.ll.ticketrush.global.jpa.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 회원. Phase 0 에서는 인증(JWT/OAuth2)을 뒤로 미루고, 예매 주체를 식별하는 최소 정보만 둔다.
 * (예매 API 는 당분간 memberId 를 직접 받아 단순화 → 동시성 학습에 집중)
 */
@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class Member extends BaseEntity {

    @Column(nullable = false)
    private String username;

    private String nickname;
}

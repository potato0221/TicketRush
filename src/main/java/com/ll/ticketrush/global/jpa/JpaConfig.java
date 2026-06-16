package com.ll.ticketrush.global.jpa;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

/**
 * JPA Auditing 활성화 (BaseEntity 의 createDate/modifyDate 자동 채움).
 * 메인 클래스에서 분리해 테스트에서 Auditing 만 끄고 켜기 쉽게 둔다.
 */
@Configuration
@EnableJpaAuditing
public class JpaConfig {
}

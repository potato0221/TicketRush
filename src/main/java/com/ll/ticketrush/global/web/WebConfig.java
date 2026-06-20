package com.ll.ticketrush.global.web;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Phase 4B — 대기열 입장 검증 인터셉터 등록.
 * 예매 엔드포인트({@code /api/v1/performances/{id}/reservations})에만 적용한다.
 */
@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final AdmissionInterceptor admissionInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(admissionInterceptor)
                .addPathPatterns("/api/v1/performances/*/reservations");
    }
}

package com.ll.ticketrush;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

import java.util.TimeZone;

/**
 * 선착순 티켓팅 플랫폼 — 동시성/Redis/Kafka 학습용 백엔드 포트폴리오.
 *
 * @ConfigurationPropertiesScan : custom.* 설정을 CustomProperties record 로 바인딩 (static AppConfig 대체)
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class TicketRushApplication {

    @PostConstruct
    void init() {
        // 예매 오픈 시각(openAt) / HOLD 만료(expiresAt) 등 시간 의존 로직의 기준을 한국 시간으로 고정
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Seoul"));
    }

    public static void main(String[] args) {
        SpringApplication.run(TicketRushApplication.class, args);
    }
}

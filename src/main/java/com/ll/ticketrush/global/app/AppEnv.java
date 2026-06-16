package com.ll.ticketrush.global.app;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 프로필 판별(static 금지). 필요한 빈에서 생성자 주입으로 받아 appEnv.isProd() 형태로 사용.
 */
@Component
public class AppEnv {

    private final Environment environment;

    public AppEnv(Environment environment) {
        this.environment = environment;
    }

    public boolean isProd() {
        return environment.matchesProfiles("prod");
    }

    public boolean isDev() {
        return environment.matchesProfiles("dev");
    }
}

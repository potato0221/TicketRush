package com.ll.ticketrush.global.redis;

import com.ll.ticketrush.global.app.CustomProperties;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Phase 3 ④ — Redisson 클라이언트 설정.
 *
 * <p>redisson-spring-boot-starter(자동설정) 대신 redisson core 를 쓰고 여기서 직접 빈을 등록한다.
 * → "어떤 설정으로 Redis 에 붙는지"가 코드에 그대로 드러나 학습에 유리하다.
 *
 * <p>접속 정보는 spring.data.redis.* (RedisProperties)를 재사용해 StringRedisTemplate 과 같은 Redis 를 본다.
 */
@Configuration
public class RedissonConfig {

    /**
     * destroyMethod="shutdown": 컨텍스트 종료 시 Redisson 의 netty 스레드/커넥션을 정리.
     */
    @Bean(destroyMethod = "shutdown")
    public RedissonClient redissonClient(RedisProperties props, CustomProperties custom) {
        Config config = new Config();
        // watchdog TTL: leaseTime 없이 tryLock 시 이 값으로 잡고 1/3 마다 자동 연장 (기본 30s)
        config.setLockWatchdogTimeout(custom.redis().lock().watchdogTimeoutMs());
        config.useSingleServer()                                          // 단일 노드 모드 (Phase 3)
                .setAddress("redis://" + props.getHost() + ":" + props.getPort());
        return Redisson.create(config);
    }
}

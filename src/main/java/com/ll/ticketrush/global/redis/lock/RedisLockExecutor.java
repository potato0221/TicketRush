package com.ll.ticketrush.global.redis.lock;

import com.ll.ticketrush.global.app.CustomProperties;
import com.ll.ticketrush.global.exceptions.GlobalException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Phase 3 ③ — 직접 구현 분산락의 "고수준 템플릿".
 *
 * <p>비즈니스 코드는 이 한 메서드만 쓴다:
 * <pre>
 *   lockExecutor.withLock("seat:" + seatId, () -> {
 *       // ← 이 블록은 같은 자원에 대해 전 클러스터에서 단 1개만 실행됨
 *   });
 * </pre>
 *
 * <p>흐름: <b>토큰 발급 → waitTime 동안 SET NX 재시도(spin) → 성공 시 작업 실행 → finally 에서 내 토큰일 때만 해제</b>.
 * leaseTime(TTL) 안에 작업이 끝난다는 가정이며, 못 끝내면 "TTL 조기만료" 함정이 터진다(테스트로 재현).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RedisLockExecutor {

    private final DistributedLock lock;
    private final CustomProperties props;

    /** 결과를 반환하는 작업을 분산락 안에서 실행. */
    public <T> T withLock(String resource, Supplier<T> action) {
        CustomProperties.Redis.Lock cfg = props.redis().lock();
        return withLock(
                resource,
                Duration.ofMillis(cfg.waitTimeMs()),
                Duration.ofMillis(cfg.leaseTimeMs()),
                Duration.ofMillis(cfg.retryIntervalMs()),
                action
        );
    }

    /**
     * 파라미터를 직접 받는 버전 (테스트에서 TTL/대기시간을 극단값으로 줘서 함정을 재현할 때 사용).
     *
     * @param waitTime  락 못 잡으면 이 시간까지 재시도하다 포기
     * @param leaseTime 락 TTL — 이 시간 지나면 Redis 가 자동 해제
     * @param retry     재시도 간격
     */
    public <T> T withLock(String resource, Duration waitTime, Duration leaseTime, Duration retry, Supplier<T> action) {
        String lockKey = DistributedLock.key(resource);
        String token = UUID.randomUUID().toString();   // 이번 락의 "주인" 식별값

        boolean acquired = acquire(lockKey, token, waitTime, leaseTime, retry);
        if (!acquired) {
            // waitTime 안에 못 잡음 → 사실상 남이 점유 중. 빠르게 실패(fail-fast).
            throw GlobalException.seatNotAvailable();
        }

        try {
            return action.get();          // 임계구역: 같은 resource 에 대해 클러스터 전체에서 단 1개
        } finally {
            lock.unlock(lockKey, token);  // 내 토큰일 때만 해제 (Lua 원자)
        }
    }

    /** void 작업용 오버로드. */
    public void withLock(String resource, Runnable action) {
        withLock(resource, () -> {
            action.run();
            return null;
        });
    }

    /** waitTime 동안 retry 간격으로 SET NX 를 반복 시도. */
    private boolean acquire(String lockKey, String token, Duration waitTime, Duration leaseTime, Duration retry) {
        long deadline = System.nanoTime() + waitTime.toNanos();
        while (true) {
            if (lock.tryLock(lockKey, token, leaseTime)) {
                return true;
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(retry.toMillis());   // 잠깐 자고 재시도(busy-spin 완화)
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }
}

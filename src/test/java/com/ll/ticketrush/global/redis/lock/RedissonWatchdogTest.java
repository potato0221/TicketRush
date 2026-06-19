package com.ll.ticketrush.global.redis.lock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 3 ④ — 함정(a) 재방문: "작업 > 락 TTL" 시나리오를 Redisson 으로 다시 돌린다.
 *
 * <p>직접 구현(DistributedLockPitfallTest 의 함정 a)에서는 임계구역에 둘이 동시 진입했다.
 * 같은 시나리오를 Redisson 으로:
 * <ul>
 *   <li><b>watchdog ON</b> (leaseTime 없이 tryLock): TTL(테스트 1초)이 만료될 뻔할 때마다 자동 연장
 *       → 작업(1.8초)이 길어도 락 유지 → 동시 진입 없음 (maxInside == 1) ✅</li>
 *   <li><b>watchdog OFF</b> (leaseTime 명시): 직접 구현과 똑같이 락 조기만료 → 동시 진입 (maxInside >= 2)</li>
 * </ul>
 * watchdog TTL 은 custom.redis.lock.watchdog-timeout-ms (테스트 1000ms)로 짧게 둬서 빠르게 관찰한다.
 *
 * <p>★실제 Redis 필요.
 */
@SpringBootTest
class RedissonWatchdogTest {

    @Autowired RedissonClient redisson;

    private static final String LOCK_NAME = "lock:watchdog-test";
    private static final long TASK_MS = 1_800;   // 작업 1.8초 (watchdog TTL 1초보다 김)

    @AfterEach
    void tearDown() {
        RLock lock = redisson.getLock(LOCK_NAME);
        if (lock.isLocked()) {
            lock.forceUnlock();   // 테스트 잔여 락 정리
        }
    }

    @Test
    @DisplayName("watchdog ON — 작업이 TTL 보다 길어도 자동 연장으로 락 유지 → 동시 진입 없음")
    void watchdogKeepsLockAlive() throws InterruptedException {
        // leaseTime 인자를 안 줌 → watchdog 활성 (TTL 1초, 약 0.33초마다 연장)
        int maxInside = measureMaxConcurrent(lock -> lock.tryLock(5_000, TimeUnit.MILLISECONDS));

        assertThat(maxInside)
                .as("watchdog 이 TTL 을 계속 연장 → 1.8초 작업 내내 락 유지 → 임계구역엔 항상 1명")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("watchdog OFF — leaseTime 명시하면 직접구현과 똑같이 조기만료 → 동시 진입")
    void explicitLeaseExpires() throws InterruptedException {
        // leaseTime 800ms 명시 → watchdog 꺼짐. 작업 1.8초 > 800ms 라 락이 조기만료된다.
        int maxInside = measureMaxConcurrent(lock -> lock.tryLock(5_000, 800, TimeUnit.MILLISECONDS));

        assertThat(maxInside)
                .as("leaseTime 명시 → watchdog OFF → 800ms 에 만료 → 둘이 동시 진입 (함정 a 재현)")
                .isGreaterThanOrEqualTo(2);
    }

    // ── 두 스레드가 같은 락으로 임계구역에 들어갈 때, 관측된 최대 동시 진입 수를 잰다 ──
    private int measureMaxConcurrent(LockAttempt attempt) throws InterruptedException {
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger max = new AtomicInteger();

        Runnable worker = () -> {
            RLock lock = redisson.getLock(LOCK_NAME);
            boolean acquired;
            try {
                acquired = attempt.tryLock(lock);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (!acquired) return;
            try {
                int now = inside.incrementAndGet();
                max.accumulateAndGet(now, Math::max);
                Thread.sleep(TASK_MS);
                inside.decrementAndGet();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        };

        Thread t1 = new Thread(worker);
        Thread t2 = new Thread(worker);
        t1.start();
        Thread.sleep(50);   // t1 이 먼저 락을 잡도록 약간의 시차
        t2.start();
        t1.join();
        t2.join();
        return max.get();
    }

    @FunctionalInterface
    private interface LockAttempt {
        boolean tryLock(RLock lock) throws InterruptedException;
    }
}

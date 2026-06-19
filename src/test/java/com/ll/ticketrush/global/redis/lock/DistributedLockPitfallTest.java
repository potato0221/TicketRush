package com.ll.ticketrush.global.redis.lock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 3 ③ — 직접 구현 분산락의 "함정"을 테스트로 재현(터뜨림)한다.
 * 이 테스트들은 "잘 됨"이 아니라 "버그가 실제로 일어남" 또는 "방어책이 막아냄"을 박제한다.
 *
 * <p>★실제 Redis 필요 (docker compose up -d redis).
 *
 * <ul>
 *   <li>(b) 남의 락 삭제 — 순진한 DEL 이 남의 락을 지움 → Lua 토큰검사로 방어 ✅</li>
 *   <li>(c) TTL 없는 데드락 — 죽은 주인의 락이 영원히 안 풀림 → PX(TTL)로 방어 ✅</li>
 *   <li>(a) TTL 조기만료 — 작업이 TTL 보다 길면 둘이 동시 진입 → 직접구현으론 못 막음 ❌ (④ Redisson watchdog)</li>
 * </ul>
 */
@SpringBootTest
class DistributedLockPitfallTest {

    @Autowired DistributedLock lock;
    @Autowired RedisLockExecutor lockExecutor;
    @Autowired StringRedisTemplate redis;

    private String key;

    @BeforeEach
    void setUp() {
        key = DistributedLock.key("pitfall");
        redis.delete(key);   // 깨끗한 상태에서 시작
    }

    @AfterEach
    void tearDown() {
        redis.delete(key);
    }

    // ─────────────────────────────────────────────────────────────
    // 함정 (b) — 순진한 unlock(DEL)은 "남의 락"을 지운다
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("함정(b) 남의 락 삭제 — 순진한 DEL 은 남의 락을 지운다 / Lua 토큰검사는 막는다")
    void naiveUnlock_deletesOthersLock() throws InterruptedException {
        // 1) A 가 짧은 TTL(200ms) 로 락 획득
        assertThat(lock.tryLock(key, "token-A", Duration.ofMillis(200))).isTrue();

        // 2) TTL 만료 대기 → A 락 자동 해제 (A 의 작업이 200ms 보다 길었다고 가정)
        Thread.sleep(300);

        // 3) B 가 같은 좌석 락을 새로 정상 획득 → 이제 좌석의 주인은 B
        assertThat(lock.tryLock(key, "token-B", Duration.ofSeconds(5))).isTrue();

        // 4) ❌ A 가 뒤늦게 순진한 unlock 호출 → 주인 확인 없이 그냥 DEL → B 의 락이 증발
        lock.unlockNaive(key);
        assertThat(redis.opsForValue().get(key))
                .as("순진한 DEL 은 B 의 락까지 지워버렸다 (= 락 깨짐, 오버셀 재발 위험)")
                .isNull();

        // ── 대조: Lua unlock 은 토큰이 다르면 손대지 않는다 ──
        // 5) B 가 다시 락 획득
        assertThat(lock.tryLock(key, "token-B", Duration.ofSeconds(5))).isTrue();
        // 6) ✅ A(엉뚱한 토큰)로 Lua unlock 시도 → 토큰 불일치라 DEL 안 함 → B 락 보존
        lock.unlock(key, "token-A");
        assertThat(redis.opsForValue().get(key))
                .as("Lua unlock 은 '내 토큰일 때만' 지우므로 B 의 락을 보존한다")
                .isEqualTo("token-B");
    }

    // ─────────────────────────────────────────────────────────────
    // 함정 (c) — TTL 이 없으면 데드락
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("함정(c) 데드락 — TTL 없이 잡고 못 풀면 영원히 막힘 / PX(TTL)는 자동 회복")
    void noTtl_causesDeadlock() throws InterruptedException {
        // 1) ❌ TTL 없이 락 획득(setIfAbsent 에 만료 안 줌) + 주인이 죽어 unlock 못 함
        assertThat(redis.opsForValue().setIfAbsent(key, "dead-owner")).isTrue();

        // 2) 이후 누구도 이 좌석 락을 못 잡는다 — 0.5초간 재시도해도 계속 실패(데드락)
        boolean everAcquired = false;
        for (int i = 0; i < 5; i++) {
            if (lock.tryLock(key, "next", Duration.ofMillis(100))) {
                everAcquired = true;
                break;
            }
            Thread.sleep(100);
        }
        assertThat(everAcquired)
                .as("TTL 이 없으니 죽은 주인의 락이 영원히 남아 아무도 못 잡는다 (데드락)")
                .isFalse();

        // ── 대조: TTL(PX)을 줬다면 만료 후 자동 회복 ──
        redis.delete(key);
        assertThat(redis.opsForValue().setIfAbsent(key, "dead-owner", Duration.ofMillis(200))).isTrue();
        Thread.sleep(300);   // TTL 만료 대기
        assertThat(lock.tryLock(key, "next", Duration.ofSeconds(5)))
                .as("TTL 만료 후엔 다음 사람이 정상 획득 (데드락 자동 해소)")
                .isTrue();
    }

    // ─────────────────────────────────────────────────────────────
    // 함정 (a) — 작업이 TTL 보다 길면 락이 조기만료되어 "둘이 동시 진입"
    //           ※ 직접 구현(SET NX PX + Lua)으로는 못 막는다 → ④ Redisson watchdog 의 존재 이유
    // ─────────────────────────────────────────────────────────────
    @Test
    @DisplayName("함정(a) TTL 조기만료 — 작업>TTL 이면 임계구역에 둘이 동시 진입 (직접구현의 한계)")
    void leaseExpiry_allowsConcurrentEntry() throws InterruptedException {
        Duration shortLease = Duration.ofMillis(300);   // 락 TTL 은 300ms
        long longTaskMs = 600;                           // 그런데 작업은 600ms (TTL 보다 김!)

        AtomicInteger inside = new AtomicInteger();      // 지금 임계구역 안에 있는 스레드 수
        AtomicInteger maxInside = new AtomicInteger();   // 관측된 최대 동시 진입 수

        Runnable worker = () -> lockExecutor.withLock(
                "pitfall",
                Duration.ofSeconds(5),     // waitTime: 넉넉히 기다림
                shortLease,                // leaseTime(TTL): 300ms
                Duration.ofMillis(50),     // retry 간격
                () -> {
                    int now = inside.incrementAndGet();
                    maxInside.accumulateAndGet(now, Math::max);
                    try {
                        Thread.sleep(longTaskMs);    // TTL(300ms)보다 긴 작업 → 그 사이 락이 만료된다
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    inside.decrementAndGet();
                    return null;
                });

        Thread t1 = new Thread(worker);
        Thread t2 = new Thread(worker);
        t1.start();
        Thread.sleep(50);    // t1 이 먼저 락을 잡도록 약간의 시차
        t2.start();
        t1.join();
        t2.join();

        // t1 이 락(TTL 300ms)을 잡고 600ms 작업 → 300ms 시점에 락 자동 만료
        // → t2 가 "비어있는" 락을 새로 획득해 진입 → 임계구역에 t1, t2 가 동시에 존재
        assertThat(maxInside.get())
                .as("작업(600ms) > TTL(300ms) 이라 락이 조기만료 → 둘이 동시 진입 (직접구현으론 못 막음)")
                .isGreaterThanOrEqualTo(2);
    }
}

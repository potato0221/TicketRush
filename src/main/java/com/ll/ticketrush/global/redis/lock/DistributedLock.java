package com.ll.ticketrush.global.redis.lock;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Phase 3 ③ — 직접 구현한 Redis 분산락의 "저수준 연산" (tryLock / unlock).
 *
 * <p>락의 정체는 단 한 줄이다: {@code SET lock:key value NX PX ttl}
 * <ul>
 *   <li><b>NX</b> : key 가 없을 때만 SET 성공 → Redis 싱글스레드가 동시 요청을 줄세워 "딱 1명"만 성공</li>
 *   <li><b>PX ttl</b> : TTL. 락 잡은 인스턴스가 죽어도 자동 만료 → 데드락 방지</li>
 *   <li><b>value</b> : 락 주인 식별값(토큰). unlock 시 "내 락인지" 검사해 남의 락 삭제를 막는다</li>
 * </ul>
 *
 * <p>이 클래스는 함정을 단계적으로 보여주려고 unlock 을 3가지 버전으로 제공한다.
 * 학습용으로만 공존시키고, 최종적으로는 {@link #unlock}(Lua 원자) 만 쓴다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DistributedLock {

    private final StringRedisTemplate redis;

    /** 락 key 네이밍: lock:{resource}  (예: lock:seat:1) */
    public static String key(String resource) {
        return "lock:" + resource;
    }

    /**
     * 락 획득 1회 시도. {@code SET key token NX PX ttl} 한 방.
     *
     * @return 획득 성공 true / 이미 누가 잡고 있어 실패 false
     */
    public boolean tryLock(String lockKey, String token, Duration ttl) {
        // setIfAbsent(k, v, ttl) == SET k v NX PX ttl  (원자적 단일 명령)
        Boolean ok = redis.opsForValue().setIfAbsent(lockKey, token, ttl);
        return Boolean.TRUE.equals(ok);
    }

    // ─────────────────────────────────────────────────────────────
    //  unlock — 진화 3단계 (③의 핵심 서사)
    // ─────────────────────────────────────────────────────────────

    /**
     * unlock v1 — ❌ 순진한 버전. 주인 확인 없이 그냥 DEL.
     * <p>함정(b): 내 락이 TTL 로 이미 풀리고 다음 사람이 잡았는데, 뒤늦게 이걸 호출하면
     * "남의 락"을 내가 지워버린다. → unlockNaive 테스트로 재현한다.
     */
    public void unlockNaive(String lockKey) {
        redis.delete(lockKey);
    }

    /**
     * unlock v2 — ⚠️ 주인 확인을 추가했지만 여전히 위험. GET → (자바에서 비교) → DEL.
     * <p>GET 과 DEL 이 별도 명령이라 그 "사이"에 TTL 만료 + 남이 락 획득이 끼어들 수 있다(check-then-act race).
     * v1 보다 창은 훨씬 좁지만 원자적이지 않다. → 그래서 v3(Lua) 가 필요하다.
     */
    public void unlockCheckThenDelete(String lockKey, String token) {
        String current = redis.opsForValue().get(lockKey);
        if (token.equals(current)) {   // ← 여기와 delete 사이가 비원자 구간
            redis.delete(lockKey);
        }
    }

    /**
     * unlock v3 — ✅ 최종본. Lua 스크립트로 "GET→비교→DEL"을 하나의 원자 연산으로.
     * <p>Redis 는 Lua 스크립트 실행 동안 다른 명령을 끼워넣지 않는다(싱글스레드 + 스크립트 원자성).
     * → check-then-act race 가 사라지고, "내 토큰일 때만 삭제"가 보장된다.
     */
    public void unlock(String lockKey, String token) {
        redis.execute(
                UNLOCK_SCRIPT,
                List.of(lockKey),   // KEYS[1]
                token               // ARGV[1]
        );
    }

    /**
     * KEYS[1]=lockKey, ARGV[1]=token.
     * 저장된 값이 내 토큰과 같을 때만 DEL, 아니면 0 (남의 락이므로 손대지 않음).
     */
    private static final org.springframework.data.redis.core.script.RedisScript<Long> UNLOCK_SCRIPT =
            org.springframework.data.redis.core.script.RedisScript.of("""
                    if redis.call('get', KEYS[1]) == ARGV[1] then
                        return redis.call('del', KEYS[1])
                    else
                        return 0
                    end
                    """, Long.class);
}

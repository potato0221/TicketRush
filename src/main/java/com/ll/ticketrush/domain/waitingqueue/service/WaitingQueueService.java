package com.ll.ticketrush.domain.waitingqueue.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Phase 4B ② — Redis 대기열(Waiting Queue) 게이트.
 *
 * <p>오픈 순간 폭주를 "동시에 예매 처리계로 들어가는 수"로 제한한다(admission control).
 * 락이 "한 좌석 1명"을 보장한다면, 대기열은 "시스템 동시 입장자 수"를 상수(LIMIT)로 묶는다.
 *
 * <p>구조(Redis 3개 키, 회차별):
 * <ul>
 *   <li><b>wq:seq:{perf}</b> — 순번 발급용 단조 증가 카운터(INCR)</li>
 *   <li><b>wq:wait:{perf}</b> — 대기 ZSET. member→score(seq). score 작을수록 먼저 온 사람(FIFO)</li>
 *   <li><b>wq:admitted:{perf}</b> — 입장 SET. 크기(SCARD)가 곧 현재 동시 입장자 수 ≤ LIMIT</li>
 * </ul>
 *
 * <p>입장 판정은 {@link #ADMIT_SCRIPT} 한 번으로 원자적으로:
 * "내가 맨 앞이고 + 정원에 자리 있으면 → wait 에서 빼고 admitted 에 넣는다."
 * front 체크라 <b>엄격 FIFO</b>, SCARD 체크라 <b>동시성 상한</b>이 동시에 보장된다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WaitingQueueService {

    private final StringRedisTemplate redis;

    /** 동시 입장 정원. 이 수만큼만 예매 처리계에 동시에 들어간다. */
    @Value("${custom.queue.admission-limit:10}")
    private int admissionLimit;

    /** 입장 대기 시 폴링 간격(ms). */
    @Value("${custom.queue.poll-interval-ms:20}")
    private long pollIntervalMs;

    private static String seqKey(Long perfId) { return "wq:seq:" + perfId; }
    private static String waitKey(Long perfId) { return "wq:wait:" + perfId; }
    private static String admittedKey(Long perfId) { return "wq:admitted:" + perfId; }

    /**
     * 줄 서기. 이미 줄에 있으면 순번 유지. 반환값 = 내 순번(1-based, 대기열 안에서의 위치).
     */
    public long enqueue(Long perfId, Long memberId) {
        String member = String.valueOf(memberId);
        long seq = inc(seqKey(perfId));
        // addIfAbsent: 이미 있으면 score(순번) 안 바꿈 → 새치기 방지. (이미 있으면 seq 는 그냥 버려짐)
        redis.opsForZSet().addIfAbsent(waitKey(perfId), member, seq);
        return rank(perfId, memberId);
    }

    /** 대기열 안 내 순번(1-based). 대기열에 없으면(이미 입장했거나 끝남) -1. */
    public long rank(Long perfId, Long memberId) {
        Long r = redis.opsForZSet().rank(waitKey(perfId), String.valueOf(memberId));
        return r == null ? -1 : r + 1;
    }

    /** 현재 입장(처리계 안)해 있는 사람 수. */
    public long activeCount(Long perfId) {
        Long n = redis.opsForSet().size(admittedKey(perfId));
        return n == null ? 0 : n;
    }

    /**
     * 입장 1회 시도(non-blocking). 내가 맨 앞이고 정원에 자리 있으면 입장 처리하고 true.
     * 원자적(Lua)이라 동시에 여러 명이 같은 슬롯을 차지하는 일이 없다.
     */
    public boolean tryEnter(Long perfId, Long memberId) {
        Long ok = redis.execute(
                ADMIT_SCRIPT,
                List.of(waitKey(perfId), admittedKey(perfId)),
                String.valueOf(memberId), String.valueOf(admissionLimit)
        );
        return Long.valueOf(1).equals(ok);
    }

    /**
     * 입장할 때까지 대기(blocking). pollInterval 마다 {@link #tryEnter} 재시도.
     * @return 입장 성공 true / maxWaitMs 안에 못 들어가면 false
     */
    public boolean enter(Long perfId, Long memberId, long maxWaitMs) {
        long deadline = System.currentTimeMillis() + maxWaitMs;
        while (true) {
            if (tryEnter(perfId, memberId)) {
                return true;
            }
            if (System.currentTimeMillis() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(pollIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /** 처리 끝 → 입장 슬롯 반납. 다음 맨 앞 사람이 들어올 수 있게 된다. */
    public void leave(Long perfId, Long memberId) {
        redis.opsForSet().remove(admittedKey(perfId), String.valueOf(memberId));
    }

    /** 입장 자격 보유 여부(인터셉터에서 예매 요청 검증용). */
    public boolean isAdmitted(Long perfId, Long memberId) {
        Boolean in = redis.opsForSet().isMember(admittedKey(perfId), String.valueOf(memberId));
        return Boolean.TRUE.equals(in);
    }

    private long inc(String key) {
        Long v = redis.opsForValue().increment(key);
        return v == null ? 0 : v;
    }

    /**
     * KEYS[1]=wait ZSET, KEYS[2]=admitted SET. ARGV[1]=member, ARGV[2]=limit.
     * 맨 앞이 나이고 정원에 자리 있으면: wait 에서 제거 + admitted 추가 → 1. 아니면 0.
     */
    private static final RedisScript<Long> ADMIT_SCRIPT = RedisScript.of("""
            local front = redis.call('ZRANGE', KEYS[1], 0, 0)
            if front[1] ~= ARGV[1] then
                return 0
            end
            if redis.call('SCARD', KEYS[2]) >= tonumber(ARGV[2]) then
                return 0
            end
            redis.call('ZREM', KEYS[1], ARGV[1])
            redis.call('SADD', KEYS[2], ARGV[1])
            return 1
            """, Long.class);
}

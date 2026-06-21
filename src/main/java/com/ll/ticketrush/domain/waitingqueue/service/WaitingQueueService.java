package com.ll.ticketrush.domain.waitingqueue.service;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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
 *   <li><b>wq:admitted:{perf}</b> — 입장 ZSET. member→score(만료시각 epoch ms).
 *       비만료 원소 수가 곧 현재 동시 입장자 수 ≤ LIMIT</li>
 * </ul>
 *
 * <p>입장 판정은 {@link #ADMIT_SCRIPT} 한 번으로 원자적으로:
 * "만료분 청소 → 내가 맨 앞이고 + 정원에 자리 있으면 → wait 에서 빼고 admitted 에 (now+lease) 로 넣는다."
 * front 체크라 <b>엄격 FIFO</b>, 정원 체크라 <b>동시성 상한</b>이 동시에 보장된다.
 *
 * <p>Phase 4B ④ — 입장에 <b>TTL(lease)</b> 을 둔다. {@code leave()} 를 못 하고 사라진 유령 슬롯도
 * lease 가 지나면 다음 입장 판정 때 자동 청소된다(③ 슬롯 누수 해결). Phase 3 의 "TTL→데드락 자동복구"와 동형.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WaitingQueueService {

    private final StringRedisTemplate redis;
    private final MeterRegistry meterRegistry;   // Phase 6 ④ — 대기열 길이 게이지

    /** Phase 6 ④ — 게이지를 회차별 1회만 등록하기 위한 가드(중복 등록 방지). */
    private final Set<Long> gaugeRegistered = ConcurrentHashMap.newKeySet();

    /** 동시 입장 정원. 이 수만큼만 예매 처리계에 동시에 들어간다. */
    @Value("${custom.queue.admission-limit:10}")
    private int admissionLimit;

    /** 입장 대기 시 폴링 간격(ms). */
    @Value("${custom.queue.poll-interval-ms:20}")
    private long pollIntervalMs;

    /** 입장 유효시간(ms). 이 시간 안에 leave 안 하면 슬롯 자동 회수(유령 슬롯 방지). */
    @Value("${custom.queue.admission-lease-ms:30000}")
    private long admissionLeaseMs;

    private static String seqKey(Long perfId) { return "wq:seq:" + perfId; }
    private static String waitKey(Long perfId) { return "wq:wait:" + perfId; }
    private static String admittedKey(Long perfId) { return "wq:admitted:" + perfId; }

    /**
     * 줄 서기. 이미 줄에 있으면 순번 유지. 반환값 = 내 순번(1-based, 대기열 안에서의 위치).
     */
    public long enqueue(Long perfId, Long memberId) {
        ensureGauges(perfId);   // 이 회차의 대기열 게이지 등록(최초 1회)
        String member = String.valueOf(memberId);
        long seq = inc(seqKey(perfId));
        // addIfAbsent: 이미 있으면 score(순번) 안 바꿈 → 새치기 방지. (이미 있으면 seq 는 그냥 버려짐)
        redis.opsForZSet().addIfAbsent(waitKey(perfId), member, seq);
        return rank(perfId, memberId);
    }

    /**
     * Phase 6 ④ — 회차별 대기열 게이지 2종을 (최초 1회) 등록한다.
     * Gauge 는 Prometheus 가 긁을 때마다 함수를 호출해 "그 순간 값"을 읽는다(폴링형 지표).
     * <ul>
     *   <li><b>ticketrush.queue.waiting</b> — 현재 줄 서서 입장 대기 중인 인원(ZCARD wait)</li>
     *   <li><b>ticketrush.queue.admitted</b> — 현재 입장(처리계 진입)해 있는 인원(만료분 제외 ≤ 정원)</li>
     * </ul>
     * obj 를 {@code this}(싱글톤) 로 둬 GC 로 게이지가 사라지지 않게 한다.
     */
    private void ensureGauges(Long perfId) {
        if (!gaugeRegistered.add(perfId)) return;   // 이미 등록했으면 스킵
        Gauge.builder("ticketrush.queue.waiting", this, s -> s.waitingSize(perfId))
                .description("현재 입장 대기 중인 인원")
                .tag("performance", String.valueOf(perfId))
                .register(meterRegistry);
        Gauge.builder("ticketrush.queue.admitted", this, s -> s.activeCount(perfId))
                .description("현재 입장(처리계 진입)해 있는 인원")
                .tag("performance", String.valueOf(perfId))
                .register(meterRegistry);
    }

    /** 현재 대기 ZSET 크기(게이지 폴링용). */
    private double waitingSize(Long perfId) {
        Long n = redis.opsForZSet().zCard(waitKey(perfId));
        return n == null ? 0 : n;
    }

    /** 대기열 안 내 순번(1-based). 대기열에 없으면(이미 입장했거나 끝남) -1. */
    public long rank(Long perfId, Long memberId) {
        Long r = redis.opsForZSet().rank(waitKey(perfId), String.valueOf(memberId));
        return r == null ? -1 : r + 1;
    }

    /** 현재 입장(처리계 안)해 있는 사람 수(만료분 청소 후). */
    public long activeCount(Long perfId) {
        redis.opsForZSet().removeRangeByScore(admittedKey(perfId), 0, System.currentTimeMillis());
        Long n = redis.opsForZSet().zCard(admittedKey(perfId));
        return n == null ? 0 : n;
    }

    /**
     * 입장 1회 시도(non-blocking). 만료분 청소 후, 내가 맨 앞이고 정원에 자리 있으면 입장 처리하고 true.
     * 원자적(Lua)이라 동시에 여러 명이 같은 슬롯을 차지하거나, 만료 청소와 입장 사이에 끼어드는 일이 없다.
     */
    public boolean tryEnter(Long perfId, Long memberId) {
        long now = System.currentTimeMillis();
        Long ok = redis.execute(
                ADMIT_SCRIPT,
                List.of(waitKey(perfId), admittedKey(perfId)),
                String.valueOf(memberId), String.valueOf(admissionLimit),
                String.valueOf(now), String.valueOf(admissionLeaseMs)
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
        redis.opsForZSet().remove(admittedKey(perfId), String.valueOf(memberId));
    }

    /** 입장 자격 보유 여부(인터셉터에서 예매 요청 검증용). lease 만료 전이어야 유효. */
    public boolean isAdmitted(Long perfId, Long memberId) {
        Double expireAt = redis.opsForZSet().score(admittedKey(perfId), String.valueOf(memberId));
        return expireAt != null && expireAt > System.currentTimeMillis();
    }

    private long inc(String key) {
        Long v = redis.opsForValue().increment(key);
        return v == null ? 0 : v;
    }

    /**
     * KEYS[1]=wait ZSET, KEYS[2]=admitted ZSET.
     * ARGV[1]=member, ARGV[2]=limit, ARGV[3]=now(ms), ARGV[4]=lease(ms).
     * 만료분 청소 → 맨 앞이 나이고 정원에 자리 있으면 wait 제거 + admitted(now+lease) 추가 → 1, 아니면 0.
     */
    private static final RedisScript<Long> ADMIT_SCRIPT = RedisScript.of("""
            redis.call('ZREMRANGEBYSCORE', KEYS[2], 0, ARGV[3])
            local front = redis.call('ZRANGE', KEYS[1], 0, 0)
            if front[1] ~= ARGV[1] then
                return 0
            end
            if redis.call('ZCARD', KEYS[2]) >= tonumber(ARGV[2]) then
                return 0
            end
            redis.call('ZREM', KEYS[1], ARGV[1])
            redis.call('ZADD', KEYS[2], tonumber(ARGV[3]) + tonumber(ARGV[4]), ARGV[1])
            return 1
            """, Long.class);
}

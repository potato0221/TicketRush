package com.ll.ticketrush.global.redis;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Phase 5 ③ — 멱등성 가드. Kafka 는 at-least-once(적어도 한 번)라 같은 메시지가 두 번 올 수 있다.
 * "이 사건을 이미 처리했는가?"를 Redis 로 원자적으로 판정해, 두 번째부터는 건너뛰게 한다.
 *
 * <p>핵심은 {@code SET key val NX EX ttl}({@link StringRedisTemplate#opsForValue()}.setIfAbsent):
 * <ul>
 *   <li>키가 <b>없을 때만</b> 세팅 성공 → {@code true} 반환 = "처음 봄, 처리 진행"</li>
 *   <li>이미 있으면 세팅 실패 → {@code false} = "이미 처리함, 중복 → 건너뛰기"</li>
 * </ul>
 * Phase 3 분산락에서 쓴 SETNX 와 같은 원자성. "검사+기록"이 한 명령이라 동시 중복도 막힌다.
 *
 * <p>TTL 을 두는 이유: 멱등 기록을 영원히 쌓을 순 없다. "중복이 현실적으로 올 수 있는 창"(재시도/리밸런스)
 * 만 덮으면 충분하므로 유한 보관 후 자동 삭제한다.
 */
@Component
@RequiredArgsConstructor
public class IdempotencyGuard {

    private final StringRedisTemplate redis;

    /** 멱등 기록 보관 기간. 이 창 안에서의 재전달 중복을 막는다. */
    private static final Duration TTL = Duration.ofHours(6);

    /**
     * 처음 보는 사건이면 기록하고 {@code true}, 이미 본 사건이면 {@code false}.
     *
     * @param scope 처리 주체별 네임스페이스(예: notification/settlement/stats).
     *              그룹마다 독립 처리하므로 scope 를 분리해야 "알림은 처리했지만 정산은 아직" 을 구분한다.
     * @param id    사건 식별자(여기선 reservationId)
     */
    public boolean firstSeen(String scope, Object id) {
        String key = "idem:" + scope + ":" + id;
        Boolean set = redis.opsForValue().setIfAbsent(key, "1", TTL);
        return Boolean.TRUE.equals(set);
    }
}

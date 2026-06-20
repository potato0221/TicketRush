package com.ll.ticketrush.domain.waitingqueue;

import com.ll.ticketrush.domain.waitingqueue.service.WaitingQueueService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 4B ④ — 입장 TTL(lease)로 ③의 "슬롯 누수"를 잡았음을 검증하는 회귀 가드.
 *
 * <p>③에서는 입장자가 {@code leave()} 없이 사라지면 유령이 정원을 영원히 막았다.
 * 이제 입장에 lease 를 두어, 떠나지 않은 슬롯도 lease 만료 후 다음 입장 판정 때 자동 청소된다.
 * → "lease 전엔 막혀 있다가, lease 지나면 뒷사람이 들어온다."
 *
 * <p>★실제 Redis 필요. (테스트 application.yml 의 custom.queue.admission-lease-ms=1000)
 */
@SpringBootTest
class WaitingQueueLeaseRecoveryTest {

    @Autowired WaitingQueueService queue;
    @Autowired StringRedisTemplate redis;

    @Value("${custom.queue.admission-limit:10}")
    int admissionLimit;
    @Value("${custom.queue.admission-lease-ms:1000}")
    long leaseMs;

    private static final long PERF = 998L;

    @BeforeEach
    void setUp() {
        redis.delete(List.of("wq:seq:" + PERF, "wq:wait:" + PERF, "wq:admitted:" + PERF));
    }

    @Test
    @DisplayName("④ 슬롯 자동 회수 — 유령이 정원을 막아도 lease 만료 후엔 뒷사람이 입장한다")
    void leasedSlots_reclaimedAfterExpiry() throws InterruptedException {
        // 1) 정원만큼 입장 + leave 안 함(유령). 단, 이번엔 lease 가 걸려 있다.
        for (int m = 1; m <= admissionLimit; m++) {
            queue.enqueue(PERF, (long) m);
            assertThat(queue.enter(PERF, (long) m, 2_000)).isTrue();
        }
        long newcomer = 999L;
        queue.enqueue(PERF, newcomer);

        // 2) lease 만료 전 — 아직 유령이 정원을 점유 → 입장 실패
        assertThat(queue.enter(PERF, newcomer, leaseMs / 2))
                .as("lease 전엔 유령이 슬롯을 쥐고 있어 못 들어옴").isFalse();

        // 3) lease 가 지나도록 대기 → 다음 입장 판정 때 유령 슬롯 자동 청소
        Thread.sleep(leaseMs + 500);

        boolean entered = queue.enter(PERF, newcomer, 2_000);

        System.out.println("════════ 입장 슬롯 자동 회수 ════════");
        System.out.println(" lease(ms)          : " + leaseMs);
        System.out.println(" 새 사람 입장 성공?  : " + entered + "   (lease 후 회수되어 true)");
        System.out.println("════════════════════════════════════");

        assertThat(entered)
                .as("lease 만료된 유령 슬롯이 회수되어 뒷사람이 입장(누수 해결)").isTrue();
    }
}

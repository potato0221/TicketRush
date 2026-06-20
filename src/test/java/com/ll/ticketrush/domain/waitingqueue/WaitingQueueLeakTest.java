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
 * Phase 4B ③ — 대기열의 함정: <b>입장 슬롯 누수(leak)</b> 를 박제한다.
 *
 * <p>입장한 사람이 {@code leave()} 를 못 하고 사라지면(브라우저 닫기/프로세스 크래시),
 * admitted 에 "유령"으로 영원히 남아 슬롯을 점유한다(TTL 이 없으므로). 유령이 정원을 다 채우면
 * 뒤에 줄 선 사람은 아무도 못 들어온다 — Phase 3 의 "TTL 없는 데드락"과 같은 구조.
 *
 * <p>→ ④에서 입장에 TTL(lease)을 줘서, 안 떠난 슬롯이 자동 회수되게 고친다.
 *
 * <p>★실제 Redis 필요.
 */
@SpringBootTest
class WaitingQueueLeakTest {

    @Autowired WaitingQueueService queue;
    @Autowired StringRedisTemplate redis;

    @Value("${custom.queue.admission-limit:10}")
    int admissionLimit;

    private static final long PERF = 998L;

    @BeforeEach
    void setUp() {
        redis.delete(List.of("wq:seq:" + PERF, "wq:wait:" + PERF, "wq:admitted:" + PERF));
    }

    @Test
    @DisplayName("③ 슬롯 누수 — 입장자가 leave 없이 사라지면 유령이 정원을 막아 아무도 못 들어온다")
    void leakedSlots_blockEveryoneForever() {
        // 1) 정원만큼 입장시키되, 일부러 leave() 를 호출하지 않는다(= 사라진 유령)
        for (int m = 1; m <= admissionLimit; m++) {
            queue.enqueue(PERF, (long) m);
            assertThat(queue.enter(PERF, (long) m, 2_000)).isTrue();
            // leave() 없음 → 유령 슬롯
        }
        assertThat(queue.activeCount(PERF))
                .as("정원이 유령으로 가득 참").isEqualTo(admissionLimit);

        // 2) 새 사람이 줄을 서서 입장 시도 → 유령들이 안 비켜서 영원히 대기(여기선 1.5초 안에 실패)
        long newcomer = 999L;
        queue.enqueue(PERF, newcomer);
        boolean entered = queue.enter(PERF, newcomer, 1_500);

        System.out.println("════════ 입장 슬롯 누수 ════════");
        System.out.println(" 유령 슬롯 수        : " + queue.activeCount(PERF));
        System.out.println(" 새 사람 입장 성공?  : " + entered + "   (TTL 없으면 영원히 false)");
        System.out.println("════════════════════════════════");

        assertThat(entered)
                .as("유령이 슬롯을 영원히 점유 → 뒤 사람은 못 들어옴(슬롯 누수 = 사실상 데드락)")
                .isFalse();
    }
}

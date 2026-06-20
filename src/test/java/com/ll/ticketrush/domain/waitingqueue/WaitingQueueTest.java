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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 4B ② — 대기열 게이트가 동시 입장 수를 정원(LIMIT)으로 묶고, FIFO 순번을 보장함을 검증.
 *
 * <p>①(ReservationBurstTest)에서 입장 제어 없이 peak == 50 이던 동시성이, 게이트를 통과시키면
 * peak ≤ LIMIT 으로 떨어진다. (락=좌석당 1명 / 대기열=시스템 동시 입장 LIMIT명)
 *
 * <p>★실제 Redis 필요.
 */
@SpringBootTest
class WaitingQueueTest {

    @Autowired WaitingQueueService queue;
    @Autowired StringRedisTemplate redis;

    @Value("${custom.queue.admission-limit:10}")
    int admissionLimit;

    private static final long PERF = 999L;   // DB 무관, 대기열은 순수 Redis(회차 키)
    private static final int USERS = 50;

    @BeforeEach
    void setUp() {
        redis.delete(List.of("wq:seq:" + PERF, "wq:wait:" + PERF, "wq:admitted:" + PERF));
    }

    @Test
    @DisplayName("② 게이트 — 50명이 몰려도 동시 입장은 정원(LIMIT) 이하, 전원은 결국 통과")
    void gate_boundsConcurrency() throws InterruptedException {
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger admittedTotal = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(USERS);
        CountDownLatch ready = new CountDownLatch(USERS);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(USERS);

        for (int i = 1; i <= USERS; i++) {
            long memberId = i;
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();
                    queue.enqueue(PERF, memberId);                  // 줄 서기
                    boolean in = queue.enter(PERF, memberId, 15_000); // 입장까지 대기
                    if (in) {
                        admittedTotal.incrementAndGet();
                        int now = inFlight.incrementAndGet();
                        peak.accumulateAndGet(now, Math::max);
                        try {
                            Thread.sleep(20);                       // 예매 처리 흉내
                        } finally {
                            inFlight.decrementAndGet();
                            queue.leave(PERF, memberId);            // 슬롯 반납 → 다음 사람 입장
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    done.countDown();
                }
            });
        }

        ready.await();
        start.countDown();
        done.await();
        pool.shutdown();

        System.out.println("════════ 대기열 게이트 ════════");
        System.out.println(" 동시 접속(요청)     : " + USERS);
        System.out.println(" 입장 정원(LIMIT)    : " + admissionLimit);
        System.out.println(" 동시 입장 최대(peak): " + peak.get() + "   (정원 이하여야 정상)");
        System.out.println(" 결국 통과한 인원    : " + admittedTotal.get());
        System.out.println("════════════════════════════════");

        assertThat(peak.get())
                .as("게이트가 동시 입장을 정원 이하로 묶는다(①의 50 → 정원)")
                .isLessThanOrEqualTo(admissionLimit);
        assertThat(peak.get())
                .as("그래도 정원만큼은 병렬로 들임(1명씩 직렬화가 아님)")
                .isGreaterThan(1);
        assertThat(admittedTotal.get())
                .as("굶는 사람 없이 전원 결국 통과(FIFO)")
                .isEqualTo(USERS);
    }

    @Test
    @DisplayName("② 순번 — 먼저 줄 선 사람이 작은 순번(FIFO)")
    void enqueue_givesFifoRank() {
        assertThat(queue.enqueue(PERF, 11L)).isEqualTo(1);
        assertThat(queue.enqueue(PERF, 22L)).isEqualTo(2);
        assertThat(queue.enqueue(PERF, 33L)).isEqualTo(3);
        // 이미 줄 선 사람은 다시 호출해도 순번 유지(새치기 방지)
        assertThat(queue.enqueue(PERF, 11L)).as("재요청해도 순번 유지").isEqualTo(1);
    }

    @Test
    @DisplayName("② 입장 순서 — 뒷번호는 앞번호를 절대 앞지르지 못한다(실무에서 터지는 새치기 버그 방어)")
    void admission_isStrictlyFifo_noCutting() {
        int n = admissionLimit + 2;                 // 정원보다 2명 많게(정원 초과 상황까지)
        for (long m = 1; m <= n; m++) {
            queue.enqueue(PERF, m);                  // 1..n 순서대로 줄 섬
        }

        // (1) 아직 맨 앞(1)이 입장 안 했는데 뒷사람(2)이 먼저 들어가려 하면 거부
        assertThat(queue.tryEnter(PERF, 2L))
                .as("앞사람(1)이 있는데 2가 새치기 시도 → 거부").isFalse();

        // (2) 맨 앞부터 순서대로만 입장 (정원만큼)
        for (long m = 1; m <= admissionLimit; m++) {
            assertThat(queue.tryEnter(PERF, m))
                    .as(m + "번은 자기 차례(front)라 입장").isTrue();
        }

        // (3) 정원이 꽉 참. front 는 이제 (limit+1). 그래도:
        long earlier = admissionLimit + 1L;         // 앞번호
        long later = admissionLimit + 2L;           // 뒷번호
        assertThat(queue.tryEnter(PERF, later))
                .as("뒷번호는 front 가 아니라 거부").isFalse();
        assertThat(queue.tryEnter(PERF, earlier))
                .as("앞번호라도 정원이 꽉 차면 대기").isFalse();

        // (4) 한 자리 비면 → 뒷번호가 아니라 '앞번호'가 들어간다 (새치기 불가)
        queue.leave(PERF, 1L);
        assertThat(queue.tryEnter(PERF, later))
                .as("자리 났어도 뒷번호는 여전히 거부(앞번호 우선)").isFalse();
        assertThat(queue.tryEnter(PERF, earlier))
                .as("빈 자리는 앞번호 차지 → 입장 순서 == 줄 순서").isTrue();
    }
}

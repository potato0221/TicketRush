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
}

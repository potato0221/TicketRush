package com.ll.ticketrush.domain.reservation.service;

import com.ll.ticketrush.domain.member.entity.Member;
import com.ll.ticketrush.domain.member.repository.MemberRepository;
import com.ll.ticketrush.domain.reservation.entity.Reservation;
import com.ll.ticketrush.domain.reservation.entity.ReservationStatus;
import com.ll.ticketrush.domain.reservation.repository.ReservationRepository;
import com.ll.ticketrush.domain.seat.entity.Seat;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import com.ll.ticketrush.global.app.CustomProperties;
import com.ll.ticketrush.global.exceptions.GlobalException;
import com.ll.ticketrush.global.redis.CacheConfig;
import com.ll.ticketrush.global.redis.lock.RedisLockExecutor;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 예매(좌석 점유) 서비스. 동일한 "좌석 점유"를 두 가지 동시성 제어 방식으로 제공한다.
 *
 * <ul>
 *   <li>{@link #reserve} — 비관적 락(PESSIMISTIC_WRITE): 미리 행을 잠가 직렬화</li>
 *   <li>{@link #reserveWithOptimisticLock} — 낙관적 락(@Version)+재시도: 일단 진행, 충돌 시 재시도</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationService {

    private final MemberRepository memberRepository;
    private final SeatRepository seatRepository;
    private final ReservationRepository reservationRepository;
    private final CustomProperties props;
    private final RedisLockExecutor lockExecutor;   // Phase 3 ③ — 직접 구현 분산락
    private final RedissonClient redisson;          // Phase 3 ④ — Redisson RLock
    private final CacheManager cacheManager;        // Phase 4 ④ — 점유 후 좌석 캐시 무효화
    private final MeterRegistry meterRegistry;      // Phase 6 ④ — 비즈니스 메트릭(예매 성공/실패, 락 대기)

    /**
     * 자기 자신(프록시)을 지연 주입.
     * 낙관적 락 재시도 시 "매 시도마다 새 트랜잭션"이 필요한데, 같은 빈 내부의 직접 호출은
     * @Transactional 프록시를 타지 않아 새 트랜잭션이 안 열린다. → self 프록시 경유로 우회.
     */
    private final ObjectProvider<ReservationService> self;

    private static final int MAX_OPTIMISTIC_RETRY = 3;

    /** 어느 인스턴스가 처리했는지 로그에 찍기 위함 (멀티 인스턴스 데모). */
    @Value("${server.port:8080}")
    private String serverPort;

    /**
     * Phase 3 ⑤ 데모 전용 — 임계구역 인위적 지연(ms). 기본 0 → 평상시/테스트엔 영향 없음.
     * 멀티 인스턴스 검증 때만 program arg 로 켠다: {@code --custom.demo.critical-section-sleep-ms=50}
     * 임계구역을 넓혀, 두 콘솔의 진입~이탈 구간이 "겹치는지"를 타임스탬프로 또렷하게 보이게 한다.
     */
    @Value("${custom.demo.critical-section-sleep-ms:0}")
    private long demoCriticalSleepMs;

    /** Phase 3 ⑤ — 대조군: JVM 로컬 락. 이 맵은 인스턴스마다 따로라 멀티 인스턴스에선 직렬화가 안 된다. */
    private final ConcurrentHashMap<Long, ReentrantLock> localLocks = new ConcurrentHashMap<>();

    // ─────────────────────────────────────────────────────────────
    // Phase 2a — 비관적 락 (PESSIMISTIC_WRITE)
    // ─────────────────────────────────────────────────────────────

    /**
     * 좌석 점유(HOLD). ★비관적 락 버전.
     * findByIdForUpdate 가 좌석 행에 {@code SELECT ... FOR UPDATE} 로 쓰기 잠금을 건다.
     * 같은 좌석을 노리는 다른 트랜잭션은 대기 → 점유가 직렬화된다.
     */
    @Transactional
    public Reservation reserve(Long memberId, Long seatId) {
        Member member = findMember(memberId);
        // 🔒 좌석 행에 쓰기 잠금을 걸고 조회 (동시 접근 직렬화)
        Seat seat = seatRepository.findByIdForUpdate(seatId)
                .orElseThrow(() -> GlobalException.notFound("좌석을 찾을 수 없습니다: " + seatId));

        seat.hold();   // 락을 잡은 상태라 검사→변경 사이에 끼어들 틈이 없다
        return saveHoldReservation(member, seat);
    }

    // ─────────────────────────────────────────────────────────────
    // Phase 2b — 낙관적 락 (@Version) + 재시도
    // ─────────────────────────────────────────────────────────────

    /**
     * 좌석 점유(HOLD). ★낙관적 락 버전.
     * 락을 미리 걸지 않고 진행하다가, 커밋 시 버전 충돌이 나면 새 트랜잭션으로 재시도한다.
     * 재시도해도 좌석이 이미 HELD 면 seatNotAvailable 로 정상 실패한다.
     */
    public Reservation reserveWithOptimisticLock(Long memberId, Long seatId) {
        int attempt = 0;
        while (true) {
            try {
                return self.getObject().reserveOptimisticOnce(memberId, seatId);
            } catch (ObjectOptimisticLockingFailureException e) {
                // 다른 트랜잭션이 먼저 좌석 버전을 올림 → 충돌
                if (++attempt >= MAX_OPTIMISTIC_RETRY) {
                    // 재시도 한도 초과 → 사실상 좌석이 남에게 넘어간 것
                    throw GlobalException.seatNotAvailable();
                }
                // 루프 → 새 트랜잭션으로 좌석을 다시 읽어 재시도
            }
        }
    }

    /** 낙관적 락 1회 시도 (새 트랜잭션 단위). 락 없이 일반 조회 → 커밋 시 @Version 으로 충돌 검사. */
    @Transactional
    public Reservation reserveOptimisticOnce(Long memberId, Long seatId) {
        Member member = findMember(memberId);
        Seat seat = seatRepository.findById(seatId)   // 락 없이 일반 조회
                .orElseThrow(() -> GlobalException.notFound("좌석을 찾을 수 없습니다: " + seatId));

        seat.hold();   // 충돌 검사는 커밋 시점에 version 비교로 일어난다
        return saveHoldReservation(member, seat);
    }

    // ─────────────────────────────────────────────────────────────
    // Phase 3 — Redis 분산락
    // ─────────────────────────────────────────────────────────────

    /**
     * 좌석 점유(HOLD). ★Redis 분산락 버전.
     *
     * <p>DB 가 아니라 Redis 가 "좌석별 락 key(lock:seat:{id})"로 직렬화한다.
     * 핵심: <b>락이 트랜잭션을 바깥에서 감싼다.</b> 락 획득(Redis) → 트랜잭션 → 커밋 → 락 해제 순.
     * (만약 @Transactional 안에서 락을 잡으면, finally 해제가 커밋보다 먼저라 그 틈에 오버셀이 재발한다.)
     *
     * <p>임계구역 안은 DB 락이 필요 없다(Redis 가 이미 1명만 들여보냄) → 일반 조회로 충분.
     */
    public Reservation reserveWithDistributedLock(Long memberId, Long seatId) {
        return lockExecutor.withLock(
                "seat:" + seatId,
                () -> self.getObject().holdSeatInTx(memberId, seatId)   // 트랜잭션은 락 안쪽, 프록시 경유
        );
    }

    /**
     * 좌석 점유(HOLD). ★Redisson RLock 버전.
     *
     * <p>직접 구현(③)과 동일하게 "락이 트랜잭션을 감싼다". 다만 락 메커니즘이 Redisson 으로 바뀐다:
     * <ul>
     *   <li><b>watchdog</b>: tryLock 에 leaseTime 을 안 주면 TTL 30s 로 잡고 10s 마다 자동 연장
     *       → 작업이 길어도 락이 조기만료되지 않는다(함정 a 해결). 인스턴스가 죽으면 연장이 멈춰 자동 해제.</li>
     *   <li><b>재진입</b>: 같은 스레드가 또 잡아도 카운트만 증가(데드락 없음)</li>
     *   <li><b>pub/sub</b>: 대기 시 폴링 대신 "락 해제" 알림을 받고 깬다</li>
     * </ul>
     */
    public Reservation reserveWithRedissonLock(Long memberId, Long seatId) {
        RLock lock = redisson.getLock("lock:seat:" + seatId);
        long waitMs = props.redis().lock().waitTimeMs();

        boolean acquired;
        // Phase 6 ④ — 락 획득에 걸린 시간을 타이머로 측정(경합 심할수록 대기↑ → 병목 지표)
        Timer.Sample lockWait = Timer.start(meterRegistry);
        try {
            // ★ leaseTime 인자를 안 주는 tryLock(wait, unit) → watchdog 자동연장 활성화.
            //   (만약 tryLock(wait, lease, unit) 처럼 leaseTime 을 주면 watchdog 이 꺼진다!)
            acquired = lock.tryLock(waitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            countReservation("fail", "interrupted");
            throw GlobalException.seatNotAvailable();
        } finally {
            lockWait.stop(meterRegistry.timer("ticketrush.reservation.lock.wait"));
        }
        if (!acquired) {
            countReservation("fail", "lock_timeout");
            throw GlobalException.seatNotAvailable();   // waitTime 안에 못 잡음 → fail-fast
        }

        try {
            Reservation reservation = self.getObject().holdSeatInTx(memberId, seatId);
            countReservation("success", "ok");
            return reservation;
        } catch (RuntimeException e) {
            // 임계구역 안 실패(대개 좌석이 이미 HELD = seatNotAvailable)
            countReservation("fail", "unavailable");
            throw e;
        } finally {
            // 내가 쥔 락일 때만 해제 (watchdog 도 함께 멈춤). 재진입 카운트가 0이 되면 실제 해제.
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /** Phase 6 ④ — 예매 시도 결과 카운터. result=success|fail, reason 으로 실패 원인 분해. */
    private void countReservation(String result, String reason) {
        meterRegistry.counter("ticketrush.reservation.total", "result", result, "reason", reason)
                .increment();
    }

    /**
     * 좌석 점유(HOLD). ★대조군 — JVM 로컬 락(ReentrantLock).
     *
     * <p>단일 인스턴스에선 완벽히 직렬화되지만, 멀티 인스턴스에선 {@link #localLocks} 맵이
     * 인스턴스마다 따로 존재해 "8080의 락"과 "8081의 락"이 서로를 모른다 → 두 인스턴스가 동시 진입.
     * (우리 좌석은 DB @Version 이 최후방어라 오버셀은 안 나지만, 로그를 보면 진입이 겹친다.)
     */
    public Reservation reserveWithLocalLock(Long memberId, Long seatId) {
        ReentrantLock lock = localLocks.computeIfAbsent(seatId, k -> new ReentrantLock());
        lock.lock();
        try {
            return self.getObject().holdSeatInTx(memberId, seatId);
        } finally {
            lock.unlock();
        }
    }

    /** 분산락이 보호하는 임계구역의 DB 작업 (별도 트랜잭션). 락이 직렬화하므로 DB 락 불필요. */
    @Transactional
    public Reservation holdSeatInTx(Long memberId, Long seatId) {
        // 멀티 인스턴스 검증용 로그: 두 인스턴스의 진입~이탈 구간이 시간적으로 "겹치면" 동시 진입(락 실패).
        log.info("[:{}] ▶ 임계구역 진입  seat={} member={}", serverPort, seatId, memberId);
        try {
            sleepForDemo();   // 데모(>0) 시에만 임계구역을 넓혀 콘솔 타임스탬프로 겹침을 눈에 보이게
            Member member = findMember(memberId);
            Seat seat = seatRepository.findById(seatId)   // 락 없는 일반 조회
                    .orElseThrow(() -> GlobalException.notFound("좌석을 찾을 수 없습니다: " + seatId));

            seat.hold();
            Reservation saved = saveHoldReservation(member, seat);
            log.info("[:{}] ◀ 임계구역 처리완료 seat={} → HELD", serverPort, seatId);
            return saved;
        } catch (RuntimeException e) {
            // 실패도 이탈을 찍어 진입↔이탈 괄호를 맞춘다(좌석이 이미 HELD 면 seatNotAvailable).
            // ※ 낙관락 충돌(local 대조군)은 커밋 시점=이 메서드 바깥이라 여기서 안 잡힘 → 진입 로그 겹침으로 판단.
            log.info("[:{}] ◀ 임계구역 이탈(실패) seat={} ({})", serverPort, seatId, e.getClass().getSimpleName());
            throw e;
        }
    }

    /** Phase 3 ⑤ 데모 전용 지연. demoCriticalSleepMs 가 0 이하면 아무것도 안 한다(평상시 경로 무변경). */
    private void sleepForDemo() {
        if (demoCriticalSleepMs <= 0) return;
        try {
            Thread.sleep(demoCriticalSleepMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ─────────────────────────────────────────────────────────────
    // 공통
    // ─────────────────────────────────────────────────────────────

    private Member findMember(Long memberId) {
        return memberRepository.findById(memberId)
                .orElseThrow(() -> GlobalException.notFound("회원을 찾을 수 없습니다: " + memberId));
    }

    private Reservation saveHoldReservation(Member member, Seat seat) {
        LocalDateTime expiresAt = LocalDateTime.now()
                .plusSeconds(props.reservation().holdTimeoutSeconds());
        Reservation reservation = Reservation.builder()
                .member(member)
                .seat(seat)
                .status(ReservationStatus.HOLD)
                .expiresAt(expiresAt)
                .build();
        Reservation saved = reservationRepository.save(reservation);

        // Phase 4 ④ — 좌석 상태가 바뀌었으니 그 회차의 캐시(좌석맵/잔여수)를 무효화한다.
        // seat.getPerformance() 는 LAZY 지만 지금은 트랜잭션 안이라 안전하게 로딩된다.
        evictSeatCachesAfterCommit(seat.getPerformance().getId());
        return saved;
    }

    /**
     * Phase 4 ④ — 캐시 무효화를 "커밋 이후"로 미룬다.
     * <p>커밋 *전*에 비우면, 그 틈에 들어온 조회가 아직 안 바뀐 DB 값을 다시 캐싱해 stale 이 재발한다
     * (cache-aside race). 그래서 {@link TransactionSynchronization#afterCommit()} 에서 비운다.
     * 트랜잭션이 없으면(이론상) 즉시 비운다.
     */
    private void evictSeatCachesAfterCommit(Long performanceId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictSeatCaches(performanceId);
                }
            });
        } else {
            evictSeatCaches(performanceId);
        }
    }

    private void evictSeatCaches(Long performanceId) {
        evict(CacheConfig.SEAT_MAP, performanceId);
        evict(CacheConfig.AVAILABLE_COUNT, performanceId);
    }

    private void evict(String cacheName, Object key) {
        Cache cache = cacheManager.getCache(cacheName);
        if (cache != null) {
            cache.evict(key);
        }
    }

    @Transactional(readOnly = true)
    public Reservation findById(Long reservationId) {
        return reservationRepository.findById(reservationId)
                .orElseThrow(() -> GlobalException.notFound("예매를 찾을 수 없습니다: " + reservationId));
    }

    @Transactional(readOnly = true)
    public List<Reservation> findByMember(Long memberId) {
        return reservationRepository.findByMemberId(memberId);
    }
}

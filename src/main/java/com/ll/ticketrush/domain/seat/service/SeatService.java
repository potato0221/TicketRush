package com.ll.ticketrush.domain.seat.service;

import com.ll.ticketrush.domain.seat.dto.SeatResponse;
import com.ll.ticketrush.domain.seat.entity.SeatStatus;
import com.ll.ticketrush.domain.seat.repository.SeatRepository;
import com.ll.ticketrush.global.redis.CacheConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SeatService {

    private final SeatRepository seatRepository;

    /**
     * Phase 6 ⑤ — 캐시 토글(feature flag). 기본 true(캐시 ON).
     * {@code --custom.cache.enabled=false} 로 끄면 @Cacheable 의 condition 이 false 가 되어
     * 캐시를 건너뛰고 매번 DB 직격 → k6 로 "캐시 OFF" before 수치를 git 체크아웃 없이 측정 가능.
     */
    @Value("${custom.cache.enabled:true}")
    private boolean cacheEnabled;

    public boolean isCacheEnabled() {
        return cacheEnabled;
    }

    /**
     * 회차의 전체 좌석맵 (구역/열/번호 순). Phase 4 ② — Redis 캐싱.
     * <p>캐시 히트면 메서드 본문(DB 조회)을 통째로 건너뛴다. 엔티티가 아니라 DTO 를 캐싱(직렬화 안전).
     * <p>※ 좌석 점유로 status 가 바뀌어도 이 캐시는 무효화되지 않아 stale 해진다(③에서 재현 → ④ 해결).
     * <p>{@code condition} — 캐시 토글이 켜졌을 때만 캐싱(Phase 6 ⑤ before/after 측정용).
     */
    @Cacheable(value = CacheConfig.SEAT_MAP, key = "#performanceId", condition = "#root.target.cacheEnabled")
    public List<SeatResponse> findByPerformance(Long performanceId) {
        return seatRepository.findByPerformanceIdOrderBySectionAscRowNoAscSeatNoAsc(performanceId)
                .stream()
                .map(SeatResponse::from)
                .toList();
    }

    /** 회차의 잔여(예매가능) 좌석 수. Phase 4 ② — TTL 짧게(자주 바뀌므로). */
    @Cacheable(value = CacheConfig.AVAILABLE_COUNT, key = "#performanceId", condition = "#root.target.cacheEnabled")
    public long countAvailable(Long performanceId) {
        return seatRepository.countByPerformanceIdAndStatus(performanceId, SeatStatus.AVAILABLE);
    }
}

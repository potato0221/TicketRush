package com.ll.ticketrush.global.redis;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.ll.ticketrush.domain.seat.dto.SeatResponse;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;
import org.springframework.data.redis.serializer.StringRedisSerializer;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Phase 4 ② — Redis 캐시 매니저 (Spring Cache 추상화 위에서 동작).
 *
 * <p>{@code @Cacheable} 메서드의 반환값을 Redis 에 저장/조회한다. DB 직격을 캐시 히트로 대체.
 *
 * <p>설계 결정(중요):
 * <ul>
 *   <li><b>값은 DTO(JSON)로 캐싱</b> — JPA 엔티티는 LAZY 프록시/detached 라 직렬화에 부적합(③ 함정).</li>
 *   <li><b>캐시별로 타입을 못박은 {@link Jackson2JsonRedisSerializer}</b> — {@code @class} 타입정보를
 *       끼우는 GenericJackson 방식은 record(final)+불변 List 에서 역직렬화가 어긋날 수 있다.
 *       "이 캐시 = List&lt;SeatResponse&gt;" 처럼 타입을 고정하면 round-trip 이 결정적.</li>
 *   <li><b>키는 문자열</b> — redis-cli 로 사람이 읽기 쉽게.</li>
 *   <li><b>TTL 차등</b> — 좌석맵 60s(안정) / 잔여수 10s(자주 변함). TTL = 정합성 vs herd trade-off(④).</li>
 *   <li><b>null 캐싱 금지</b> — 의미 없는 빈 값 캐싱 방지(penetration 기본 방어, 보강은 ④).</li>
 * </ul>
 *
 * <p>※ 이 단계(②)는 "갱신 시 무효화"를 일부러 넣지 않는다 → 좌석이 점유돼도 캐시가 옛값을 주는
 *    <b>stale(정합성) 문제</b>가 ③에서 터지고, ④에서 {@code @CacheEvict} 로 해결한다.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    /** 회차 좌석맵(전체 좌석 목록) 캐시 이름. */
    public static final String SEAT_MAP = "seatMap";
    /** 회차 잔여 좌석 수 캐시 이름. */
    public static final String AVAILABLE_COUNT = "availableCount";

    @Bean
    public RedisCacheManager cacheManager(RedisConnectionFactory cf) {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

        // 공통: 키는 문자열, null 캐싱 금지
        RedisCacheConfiguration base = RedisCacheConfiguration.defaultCacheConfig()
                .serializeKeysWith(SerializationPair.fromSerializer(new StringRedisSerializer()))
                .disableCachingNullValues();

        // seatMap: List<SeatResponse> 로 타입 고정
        JavaType seatListType = mapper.getTypeFactory()
                .constructCollectionType(List.class, SeatResponse.class);
        RedisCacheConfiguration seatMapCfg = base
                .entryTtl(Duration.ofSeconds(60))
                .serializeValuesWith(SerializationPair.fromSerializer(
                        new Jackson2JsonRedisSerializer<>(mapper, seatListType)));

        // availableCount: Long 으로 타입 고정
        RedisCacheConfiguration countCfg = base
                .entryTtl(Duration.ofSeconds(10))
                .serializeValuesWith(SerializationPair.fromSerializer(
                        new Jackson2JsonRedisSerializer<>(mapper, Long.class)));

        Map<String, RedisCacheConfiguration> perCache = Map.of(
                SEAT_MAP, seatMapCfg,
                AVAILABLE_COUNT, countCfg
        );

        return RedisCacheManager.builder(cf)
                .cacheDefaults(base.entryTtl(Duration.ofSeconds(30)))
                .withInitialCacheConfigurations(perCache)
                .build();
    }
}

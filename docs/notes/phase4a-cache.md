# Phase 4A — Redis 캐싱 (조회 부하 줄이기)

> Phase 3까지는 "쓰기(예매) 동시성"이 주제였다. Phase 4A는 **읽기(좌석맵/잔여수) 부하**가 주제.
> 좌석맵은 거의 안 변하는데 오픈 순간 수만 명이 새로고침 → 같은 SELECT가 DB로 폭주(thundering herd).
> ① 캐시 없이 DB 직격 재현 → ② @Cacheable 도입 → ③ stale(정합성) 함정 → ④ @CacheEvict 해결.

## 한 줄 본질
- 캐시 = "느린 진실(DB) 앞에 둔 빠른 사본". **빠름을 얻고 정합성을 (잠시) 잃는다.**
- 그래서 캐싱의 90%는 "**언제 사본을 버리나(무효화)**"의 문제다.

## 결과 (테스트로 박제)
| 단계 | 시나리오 | DB 쿼리 | 정합성 |
|---|---|---|---|
| ① 캐시 없음 | 좌석맵 30번 조회 | **30** (1:1 선형) | OK |
| ② @Cacheable | 좌석맵 30번 조회 | **1** (첫 miss만) | ⚠ stale |
| ③ (정합성 박제) | 점유 후 잔여수 조회 | — | **캐시 10 / DB 9 (거짓말)** |
| ④ @CacheEvict | 점유 후 잔여수 조회 | — | **9 / 9 (복구)** |

테스트: `SeatReadCacheTest`(①②), `SeatCacheConsistencyTest`(③→④ 회귀가드). DB 쿼리 수는 Hibernate `Statistics.getPrepareStatementCount()` 로 측정.

## 설계 결정
- **엔티티 말고 DTO를 캐싱** — JPA 엔티티는 LAZY 프록시/detached 라 JSON 직렬화에 부적합. `SeatResponse`(record) 캐싱.
- **캐시별 타입 고정 직렬화** (`Jackson2JsonRedisSerializer` 에 `List<SeatResponse>` / `Long` 타입 지정).
  - 함정: `GenericJackson2JsonRedisSerializer`(`@class` 방식)는 record(final)+불변 List 에서 역직렬화가 `LinkedHashMap` 으로 어긋날 수 있음. "이 캐시 = 이 타입"으로 고정하면 round-trip 이 결정적.
- **TTL 차등**: 좌석맵 60s(안정) / 잔여수 10s(자주 변함). TTL = 정합성 vs DB부하 사이 다이얼.
- **키는 문자열**(redis-cli 가독), **null 캐싱 금지**.

## ③→④ stale 과 무효화 (핵심)
**문제**: ②는 무효화가 없어, 좌석이 점유돼 DB가 바뀌어도 캐시는 옛값을 계속 준다.
→ "매진인데 남았다고 표시 → 클릭하면 실패". 빠른 거짓말.

**해결**: 좌석 상태가 바뀌는 지점(점유 성공)에서 그 회차 캐시를 `evict`.
```
락 획득 → 트랜잭션(점유) → 커밋 → ★캐시 evict → 락 해제
```
- ★ **반드시 "커밋 후"에 evict** (`TransactionSynchronization.afterCommit`).
  커밋 *전*에 비우면, 그 틈에 들어온 조회가 **아직 안 바뀐 DB값을 다시 캐싱** → stale 재발(cache-aside race).
- 우리 구현: `ReservationService.saveHoldReservation` → `evictSeatCachesAfterCommit(performanceId)`.

## 캐시 패턴 (트레이드오프)
| 패턴 | 읽기 | 쓰기 | 특징 |
|---|---|---|---|
| **Look-aside(우리 방식)** | miss 시 DB→캐시 적재 | DB 쓰고 **캐시 evict** | 단순/범용. miss 첫 요청은 느림, race 주의 |
| Write-through | 항상 캐시 | 캐시+DB 동시 기록 | 캐시 항상 최신, 쓰기 느림 |
| Write-behind | 항상 캐시 | 캐시 먼저, DB 나중 비동기 | 쓰기 빠름, 유실 위험 |

→ 조회 위주 + 가끔 변하는 좌석맵엔 **look-aside + evict** 가 적합.

## 못 막은(혹은 주의할) 함정 3종
| 함정 | 무엇 | 대비 |
|---|---|---|
| **Cache Stampede(스탬피드)** | 인기 키 TTL 만료 순간 동시 miss 가 전부 DB로(herd) | TTL 지터(랜덤화), **갱신은 1명만**(Phase 3 분산락 재사용: 락 잡은 1명만 DB→캐시, 나머지는 잠깐 대기/옛값), 논리적 만료(early recompute) |
| **Cache Penetration(관통)** | 존재하지 않는 키를 계속 조회 → 매번 캐시 miss→DB | null/빈값도 짧게 캐싱(우리는 null캐싱은 끔), 존재여부 Bloom filter, 입력 검증 |
| **Cache Avalanche(눈사태)** | 많은 키가 같은 시각에 일제히 만료 → DB 폭발 | TTL 분산(지터), 캐시 워밍(미리 적재), 다층 캐시 |

- **스탬피드 ↔ 분산락 연결**: "TTL 만료 시 1명만 DB 재적재"는 Phase 3의 분산락(`lock:cache:{key}`)으로 그대로 구현 가능 → Phase 들이 합쳐지는 지점.

## 면접 포인트
- "캐시 적용했는데 왜 옛 데이터?" → **무효화 전략 부재**. 어디서 데이터가 바뀌나 → 거기서 evict.
- evict 타이밍: **커밋 후**(afterCommit). 커밋 전 evict 는 race 로 stale 재발.
- 엔티티 캐싱 금지(직렬화/detached) → DTO 캐싱.
- 스탬피드 방어 = TTL 지터 + 갱신 단일화(분산락).
- TTL = 정합성 vs DB부하 다이얼. 자주 변할수록 짧게(잔여수) / 안정적일수록 길게(좌석맵).

## 한계 → 4B(대기열) 동기
캐싱은 **읽기**를 줄였다. 하지만 **쓰기(예매)** 폭주는 그대로 — 오픈 순간 수만 명이 동시에 락/DB로 돌진.
→ 4B: **대기열(Waiting Queue)** 로 "동시에 처리계로 들어가는 요청 수 자체를 상수로 제한"한다.
</content>

# Phase 2 — DB 락으로 오버셀 해결 (비관적 / 낙관적)

> Phase 1에서 재현한 오버셀(좌석 1개 → 예매 50건)을, DB 락 두 방식으로 각각 잡는다.
> 회귀 가드 테스트(`ReservationConcurrencyTest`)의 두 메서드가 모두 `success == 1` 로 통과.

## 결과
| 방식 | success | reservation rows | 비고 |
|---|---|---|---|
| (Phase 1) 락 없음 | 50 | 50 | 오버셀 ❌ |
| 비관적 락 FOR UPDATE | 1 | 1 | ✅ |
| 낙관적 락 @Version+retry | 1 | 1 | ✅ (내부적으로 충돌→재시도 다수) |

## 한 줄 본질
- **비관적**: "충돌 날 거야" → **미리 잠그고** 남은 대기
- **낙관적**: "충돌 드물 거야" → **일단 진행**, 저장 시 충돌만 검사

## SQL 레벨 차이
**비관적** (읽을 때 잠금)
```sql
SELECT * FROM seat WHERE id=1 FOR UPDATE;   -- 행 쓰기잠금 → 남들 대기, 직렬화
```
**낙관적** (저장 시 검사)
```sql
SELECT * FROM seat WHERE id=1;              -- 그냥 읽음 (version=0)
UPDATE seat SET status='HELD', version=1
 WHERE id=1 AND version=0;                   -- 0 rows면 충돌 → OptimisticLockException
```

## 코드 (이 프로젝트)
- 비관: `SeatRepository.findByIdForUpdate` (`@Lock(PESSIMISTIC_WRITE)`) → `ReservationService.reserve`
- 낙관: `Seat.@Version` + `ReservationService.reserveWithOptimisticLock`(재시도) → `reserveOptimisticOnce`(@Transactional)
- ⚠️ 재시도 함정: 같은 빈 내부 직접호출은 @Transactional 프록시를 안 타서 "새 트랜잭션"이 안 열림 → `ObjectProvider<ReservationService> self` 로 프록시 경유 호출.

## 비용 (트레이드오프)
**비관적 락**
- 🐢 처리량 저하(다들 대기), 인기 좌석이면 줄이 길어짐
- 🔌 락 쥔 채 트랜잭션 길어지면(외부 결제 호출 등) 커넥션·락 점유 → **커넥션 풀 고갈**
- 💀 여러 행을 다른 순서로 잠그면 **데드락**

**낙관적 락**
- 🔁 충돌 잦으면 **재시도 폭주**(낭비). 한정 단일 자원(좌석)엔 부적합 — 우리 테스트가 그 예
- 🛠 재시도 로직 직접 구현 필요

## 언제 뭘
| 상황 | 선택 |
|---|---|
| 충돌 잦음(인기 좌석, 선착순) | **비관적** |
| 충돌 드묾(프로필 수정, 서로 다른 좌석) | **낙관적** |
| 읽고 나서 생각시간 긺(폼 편집) | **낙관적**(DB 락 안 잡음) |
| 짧고 정합성 critical | 비관적 |

→ **티켓팅 인기좌석 = 高 contention → 비관적 락이 더 적합.**

## 면접 포인트
- "트랜잭션 걸면 동시성 되죠?" → No. 격리수준(READ_COMMITTED)은 lost update를 안 막음. 락이 별도 필요.
- 낙관 vs 비관 선택 기준 = **충돌 빈도**.
- `@Version`은 update 시 `WHERE version=?` 로 검사하고 매 수정마다 +1.
- 비관락은 커넥션/락 점유 → 락 구간을 짧게(외부호출은 락 밖에서).

## 한계 → Phase 3 동기
비관적 락도 결국 **DB 행 잠금** → 서버를 늘려도 다 같은 DB 한 행에 줄서기 → **DB가 병목/확장의 끝**.
다음: **DB에 도달하기 *전에* 동시성을 줄인다**
- Phase 3 Redis 분산락(락을 DB 밖 Redis로, 여러 서버 조율)
- Phase 4 대기열(동시에 DB로 가는 요청 수를 상수로 제한)

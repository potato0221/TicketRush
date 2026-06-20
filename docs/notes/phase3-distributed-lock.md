# Phase 3 — Redis 분산락 (직접구현 → Redisson)

> Phase 2의 DB 락은 "한 DB·한 행에 줄세우기"라 서버를 늘려도 DB가 끝의 병목.
> Phase 3는 **DB 밖(Redis)에서 여러 서버를 조율**한다.
> ①없이(=JVM 로컬락)면 멀티 인스턴스에서 깨짐 재현 → ②SET NX PX+Lua 직접구현 → ③함정 3종 해부 → ④Redisson RLock → ⑤멀티 인스턴스 실행검증.

## 한 줄 본질
- **DB 락**: "자원(행) 자체"를 잠근다. 같은 DB 안에서만 유효.
- **분산락**: "자원을 대표하는 *합의 지점*(Redis key)"을 잠근다. 프로세스·서버 경계를 넘어 1명만 통과.
- 락의 정체는 단 한 줄: `SET lock:key <token> NX PX <ttl>`

## 왜 필요했나 — 로컬락은 멀티 인스턴스에서 깨진다 (⑤ 실행검증)
좌석 1개에 8명이 8080/8081 두 인스턴스로 동시 예매. 두 콘솔 `임계구역 진입` 타임스탬프를 합쳐서 비교:

| lockType | 8080↔8081 진입 | 낙관락 충돌 | 최종 HELD |
|---|---|---|---|
| `local`(ReentrantLock) | **~5ms 차로 동시 진입(겹침)** | `ObjectOptimisticLockingFailureException` 발생 | 1 |
| `redisson` | 한쪽 끝난 뒤 다른쪽(교대, 겹침 0) | 없음 | 1 |

- **로컬락이 깨지는 이유**: `ConcurrentHashMap<Long, ReentrantLock> localLocks`가 **JVM마다 따로** 존재 → "8080의 락"과 "8081의 락"은 서로를 모름 → 동시 진입.
- 그래도 오버셀이 안 난 건 **DB `@Version`(낙관락)이 최후방어**로 늦은 커밋을 `StaleObjectStateException`으로 튕겨서. → "락 한 겹은 위험, 분산락 + DB버전 2중 방어"의 실증.
- 재현: `docs/loadtest/multi-instance.sh`, `ReservationService.reserveWithLocalLock` vs `reserveWithRedissonLock`. (데모용 임계구역 지연 `custom.demo.critical-section-sleep-ms`로 겹침을 가시화)

## unlock 진화 3단계 (③의 핵심 서사)
`DistributedLock`에 학습용으로 3버전 공존. 획득은 항상 `SET NX PX`, 차이는 **해제**에 있다.

| 버전 | 연산 | 문제 | 결론 |
|---|---|---|---|
| v1 `unlockNaive` | `DEL key` | 주인 확인 없음 → 내 락이 TTL로 풀리고 **남이 잡은 락을 내가 지움** | ❌ |
| v2 `unlockCheckThenDelete` | `GET`→(자바비교)→`DEL` | GET·DEL이 별도 명령 → 그 **틈에 만료+남이획득** 끼어듦(check-then-act race) | ⚠️ 창만 좁아짐 |
| v3 `unlock` | **Lua** `if get==token then del` | Redis 싱글스레드 + 스크립트 원자성 → "내 토큰일 때만 삭제" 보장 | ✅ 최종 |

핵심: **획득은 `SET NX PX` 한 방으로 이미 원자적**인데, **해제는 GET+DEL 2연산이라 원자성을 따로 확보(Lua)** 해야 한다.

```lua
-- KEYS[1]=lockKey, ARGV[1]=token
if redis.call('get', KEYS[1]) == ARGV[1] then
    return redis.call('del', KEYS[1])
else
    return 0   -- 남의 락이면 손대지 않음
end
```

## 함정 3종 (`DistributedLockPitfallTest`)
| 함정 | 무엇 | 원인 | 방어 |
|---|---|---|---|
| (b) 남의 락 삭제 | A가 늦게 unlock해서 B 락을 지움 | `DEL`에 주인검사 없음 | **token + Lua 검사삭제** ✅ |
| (c) 데드락 | 주인이 죽으면 락이 영원히 안 풀림 | TTL 없음 | **`PX ttl`(자동만료)** ✅ |
| (a) TTL 조기만료 | 작업>TTL이면 락이 먼저 풀려 **둘 동시진입** | 작업시간 > leaseTime | 직접구현으론 **못 막음** ❌ → ④ Redisson watchdog |

- (b)/(c)는 직접구현으로 해결되지만, **(a)는 직접구현의 근본 한계** — TTL을 길게 잡으면 죽은 주인 락이 오래 남고(=(c) 악화), 짧게 잡으면 (a)가 터지는 **딜레마**.
- 테스트는 `inside`/`maxInside` 카운터로 "임계구역 동시 진입 ≥2"를 박제 → (a)가 실제로 일어남을 증명.

## ④ Redisson RLock — (a)를 어떻게 푸나
`reserveWithRedissonLock`: `tryLock(waitTime)`만 주고 **leaseTime을 안 줌**이 포인트.

| 기능 | 동작 | 해결 |
|---|---|---|
| **watchdog** | leaseTime 생략 시 TTL 30s로 잡고 **1/3(10s)마다 자동연장** | (a) 조기만료 해결. 작업이 길어도 락 유지 |
| 죽으면 회복 | 인스턴스 죽으면 연장 멈춤 → TTL 만료로 자동해제 | (c) 데드락도 동시에 해결 |
| **재진입** | 같은 스레드가 또 잡으면 카운트만 +1 | 자기 자신과의 데드락 없음 |
| **pub/sub** | 대기 시 폴링 대신 "해제 알림" 받고 깸 | 직접구현의 `Thread.sleep(retry)` 스핀 낭비 제거 |

- ⚠️ **함정**: `tryLock(wait, lease, unit)`처럼 leaseTime을 *주면* watchdog이 꺼진다 → (a) 재발. 자동연장 쓰려면 leaseTime 빼야 함.
- ⚠️ watchdog의 그늘: 작업이 진짜로 멈추면(무한루프) **무한 연장**되어 락이 안 풀릴 수 있음 → 실무선 작업 자체에 타임아웃을 따로 둠.

## 락이 트랜잭션을 "감싼다" (순서 함정)
```
락 획득(Redis) → @Transactional 시작 → 작업 → 커밋 → 락 해제
```
- ❌ `@Transactional` **안**에서 락을 잡으면: finally의 락 해제가 **커밋보다 먼저** 일어남 → 그 틈에 다음 사람이 들어와 **오버셀 재발**.
- 그래서 락 안에서 `self.getObject().holdSeatInTx(...)` (프록시 경유 별도 트랜잭션)로 호출. 임계구역 안은 Redis가 이미 1명만 들여보내므로 **DB 락 불필요(일반 조회)**.

## DB 락 vs 분산락 (트레이드오프)
| | DB 락(비관/낙관) | Redis 분산락 |
|---|---|---|
| 잠그는 대상 | DB 행 | Redis key(자원 대표) |
| 확장성 | DB가 끝의 병목 | DB 도달 *전* 차단 → DB 부하↓ |
| 의존성 | DB만 | **Redis 추가**(또 다른 장애점) |
| 정합성 보증 | 강함(트랜잭션과 한 몸) | 락과 DB가 별개 → **정합성은 결국 DB가 최종책임**(@Version 병행 권장) |
| 실패 모드 | 데드락, 커넥션풀 고갈 | TTL 조기만료, SPOF, 클럭 |

→ **현실 해법은 택일이 아니라 계층 방어**: Redis 분산락으로 contention을 DB 앞에서 줄이고, DB `@Version`으로 최후 정합성 보장. (⑤에서 local이 깨져도 오버셀 0이던 이유)

## Redlock / SPOF 논쟁 (면접 단골)
- **단일 Redis = SPOF**: 그 Redis 죽으면 락 전체 마비. 복제(replica)를 둬도 **마스터가 락을 쓰고 복제 전 죽으면** 그 락이 유실 → 둘이 동시에 락을 "가졌다고 믿음".
- **Redlock**: Redis N대(예 5)에 독립적으로 락 걸어 **과반(N/2+1) 성공 시 획득**. 한두 대 죽어도 버팀.
- **Martin Kleppmann의 비판**: GC 일시정지·네트워크 지연으로 **클라이언트가 "내가 락 가졌다"고 착각하는 순간** TTL은 이미 만료될 수 있음 → 시간 가정에 기댄 락은 *효율(중복작업 방지)* 용도엔 OK지만 *정합성(correctness)* 보장엔 부족. 진짜 정합성은 **fencing token**(단조증가 번호를 자원 쪽에서 검증)이 필요하다고 주장.
- **antirez(Redis 저자)의 반박**: 적절한 가정 하에선 안전하다 / fencing은 별도 보강책.
- **이 프로젝트의 입장**: 분산락은 "DB 앞 contention 완화(효율)"로 쓰고, **정합성의 최종 책임은 DB `@Version`**(= 일종의 fencing 역할)에 맡긴다 → 논쟁을 우회하는 실용적 2중 방어.

## 면접 포인트
- "분산락 = `SET NX PX`"가 본질. **획득은 원자(SET NX), 해제는 Lua로 원자화**(GET+DEL race 때문).
- TTL 딜레마: 길면 죽은락 오래 남음 / 짧으면 조기만료 동시진입 → **watchdog(자동연장)** 으로 해소.
- watchdog 켜는 법 = `tryLock`에 **leaseTime 안 주기**. 주면 꺼짐.
- 분산락만으론 정합성 불완전(Redlock 논쟁) → **DB 유니크/버전 등 최종 방어 병행**.
- 락은 **트랜잭션 바깥에서** 감싸야(해제>커밋 순서 보장).

## 한계 → Phase 4 동기
분산락도 결국 **"1개 자원에 1명씩 통과"** — 인기 좌석/공연 오픈 순간엔 **수만 명이 같은 락 앞에 줄**. 락 앞 대기 자체가 폭주(스레드·커넥션 점유).
다음: **줄을 Redis/큐로 옮긴다**
- Phase 4 캐싱(좌석맵·잔여수를 Redis로 → DB 조회 자체를 줄임) + **대기열**(동시에 처리계로 들어가는 요청 수를 상수로 제한, 입장 토큰/순번 부여)
- 어제 얘기한 "대기열 우선순위(공정성 vs 처리량)"가 여기서 등장.
</content>
</invoke>

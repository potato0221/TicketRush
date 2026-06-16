# Phase 1 — 오버셀(중복 예매) 재현

> 목표: "내 코드에 동시성 버그가 있다"를 **테스트로 증명**한다. 이 빨간 실패가 프로젝트의 출발점.

## 시나리오
- 좌석 **1개**(AVAILABLE)에 회원 **100명**이 `ExecutorService` + `CountDownLatch`로 **동시에** 예매 시도.
- 테스트: `src/test/.../reservation/ReservationConcurrencyTest.java`
- 기대 정답: 성공 == **1** (한 좌석은 한 명에게만).

## 결과 (Phase 0 naive 구현 — 동시성 제어 없음) → ❌ 실패
```
동시 요청 수        : 100
예매 성공(success) : 50
예매 실패(failed)  : 50
이 좌석의 예매 row 수: 50     ← 1이어야 하는데 50! (오버셀)
좌석 최종 상태      : HELD
```
테스트 단언 `assertThat(success).isEqualTo(1)` → `expected: 1 but was: 50` 으로 **실패**.
한 좌석이 50명에게 동시 판매됨.

## 왜 50:50 인가 (랜덤 아님)
테스트 커넥션 풀 `maximum-pool-size: 50` 때문.
- 먼저 커넥션을 잡은 **50개 트랜잭션이 동시에** 좌석을 `AVAILABLE` 로 읽음(아무도 아직 커밋 안 함) → 50개 모두 `hold()` 통과 → 예매 50건 insert.
- 나머지 50개는 커넥션 대기 → 앞 50개 커밋 후 진입했을 땐 좌석이 `HELD` → `seat.hold()` 예외 → 50건 실패.
- **결론: 오버셀 규모 = read-modify-write 구간에 실제로 동시 진입한 트랜잭션 수.** (풀=10이면 ≈10:90)

## 근본 원인: read-modify-write race (lost update)
```
A: SELECT seat → AVAILABLE
B:                 SELECT seat → AVAILABLE   (B도 비었다고 봄)
A: UPDATE → HELD,  INSERT reservation(A)
B: UPDATE → HELD,  INSERT reservation(B)     (한 좌석에 2번째 예매)
```
검사(AVAILABLE)와 변경(HELD) **사이의 갭**에 다른 요청이 끼어든다.

## "트랜잭션 걸면 되는 거 아니에요?" — 아니다 (면접 핵심)
- 기본 격리수준 **READ_COMMITTED** = "커밋 안 된 값은 안 본다"는 보장일 뿐.
- "내가 읽은 값이 그대로 유지된다"는 보장이 **아님** → lost update 는 그대로 발생.
- `@Transactional` 은 원자성/롤백을 줄 뿐, **동시 접근 순서를 직렬화하지 않는다.**
- 동시성은 별도 수단이 필요: **락(비관/낙관)** 또는 **분산락** 또는 **단일 자원으로의 직렬화(Redis/큐)**.

## 다음 (Phase 2)
이 **같은 테스트**를 회귀 가드로 둔 채, `reserve()` 에 DB 락(낙관 `@Version` / 비관 `FOR UPDATE`)을 걸어
`success == 1` 로 **초록(통과)** 만든다. 그리고 각 락의 비용(직렬화 지연/재시도)을 수치로 본다.

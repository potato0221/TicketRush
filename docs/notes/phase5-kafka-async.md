# Phase 5 — Kafka 비동기 후처리

> 한 줄: **핵심 트랜잭션(돈+좌석)과 비핵심 후처리(알림/정산/통계)의 운명을 끊는다(decouple).**
> 관통 교훈 계보 — P3 "TTL→자동복구", P4 "정합성 최종책임은 DB", **P5 "후처리는 결제와 분리"**.

---

## ① 동기 후처리는 왜 문제인가 (없이 만들어 터뜨리기)

### 상황

결제 확정(`PaymentService.pay()`)이 성공하면 뒤따라 할 일이 있다.

| 후처리 | 성격 | 특징 |
|---|---|---|
| 알림(푸시/이메일) | 비핵심 | 외부 서버 왕복 → **느리고 가끔 실패** |
| 정산(매출 적립) | 비핵심 | 보통 별도 시스템/배치 |
| 통계(판매량 집계) | 비핵심 | 대시보드용, 1건 누락돼도 티켓엔 무해 |

핵심은 "돈 받고 자리 확정"뿐이다. 후처리는 늦거나 한 건 빠져도 **티켓 자체는 멀쩡**해야 한다.
그런데 이걸 `pay()` 안에서 그냥 호출하면 셋이 터진다.

### 터지는 문제

**1) 지연(latency) 합산**
`pay()` 응답시간 = 결제(빠름) + 알림 150ms + 정산 100ms + 통계 80ms ≈ **+330ms**.
좌석은 이미 확정됐는데 사용자는 알림 서버 응답까지 기다린다. 오픈 직후 트래픽에선 이 지연이
커넥션 점유시간 ↑ → throughput ↓ → 풀 고갈로 번진다. (Phase 6 k6에서 수치화)

**2) 롤백 전파(rollback propagation) — 치명적**
`pay()`는 하나의 `@Transactional`. 후처리가 같은 트랜잭션 안에서 돌면,
**통계 집계 서버가 잠깐 죽어 예외 한 번** → 결제 트랜잭션 전체 롤백.
돈은 승인됐는데 예매는 HOLD로 되돌아가고 좌석은 안 팔린 걸로 사라진다.
**"통계 따위"가 "결제"를 죽인다.** 핵심과 비핵심의 운명이 묶이면 안 되는데 묶였다.

**3) "이벤트 쓰면 분리되잖아요?" — 미신**
Spring 기본 `@EventListener`는 **발행 스레드에서, 같은 트랜잭션 안에서, 동기로** 실행된다.
이벤트로 바꿔도 1)지연·2)롤백전파는 **그대로**다. 그래서 ①은 일부러 이벤트로 발행하되
기본(동기) 리스너로 받아, "이벤트 = 비동기"라는 착각을 직접 깬다.

### 코드 (일부러 잘못 만든 버전)

```
PaymentService.pay() @Transactional
 ├─ reservation.confirm()         // 핵심
 ├─ seat.markSold()               // 핵심
 ├─ paymentRepository.save()      // 핵심
 └─ eventPublisher.publishEvent(ReservationConfirmedEvent)   // ← 여기!
        ↓ (동기·같은 트랜잭션)
        ├─ NotificationListener  @EventListener  (150ms)
        ├─ SettlementListener    @EventListener  (100ms)
        └─ SalesStatListener     @EventListener  (80ms)
```

- 이벤트 record `ReservationConfirmedEvent` — ②에서 그대로 Kafka 메시지 payload로 재사용.
  `performanceId`를 파티션 키 후보로 박아둠(회차별 순서보장 단위).
- 리스너 3종은 `domain/{notification,settlement,stats}` 에 분리 — ②에서 각자 Kafka Consumer가 된다.

### 박제 테스트 — `ConfirmPostProcessingSyncTest`

| 테스트 | 보여주는 것 |
|---|---|
| `postProcessingFailure_rollsBackPayment` | 통계 리스너 예외 → **예매 HOLD·좌석 HELD·결제 0건** 으로 롤백. 비핵심이 핵심을 죽임 |
| `happyPath_confirmsAndAggregates` | 정상이면 확정 + 통계까지 **동기로 즉시** 완료(=비동기였다면 아직일 수도) |

"통계 서버 장애"는 테스트 전용 리스너(`STATS_BROKEN` 토글)로 흉내. 동기 이벤트라 예외가
`publishEvent` → `pay()` 로 전파되어 트랜잭션이 롤백된다.

> ★ 이 테스트의 기대는 ②(Kafka)에서 **뒤집힌다**: 같은 통계 장애에도 결제는 살아남아야 한다.
> 그 전환이 Phase 5의 before/after 증거.

---

## ② Kafka 도입 — *(작성 예정)*
## ③ 내부 해부(토픽/파티션/컨슈머그룹/오프셋/멱등) — *(작성 예정)*
## ④ 대안 비교 / 면접 포인트 — *(작성 예정)*

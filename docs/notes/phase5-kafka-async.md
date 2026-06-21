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

## ② Kafka 도입 — 핵심과 후처리의 운명을 끊다

### 왜 @Async 로 안 끝내고 Kafka 까지 가나 (비동기의 등급)

후처리에 필요한 6요소: **①지연분리 ②롤백분리 ③유실방지 ④재시도 ⑤순서 ⑥확장(fan-out/scale)**

| 방식 | ①지연 | ②롤백 | ③유실 | ④재시도 | ⑤순서 | ⑥확장 |
|---|:-:|:-:|:-:|:-:|:-:|:-:|
| 동기 `@EventListener` (①) | ❌ | ❌ | — | ❌ | ❌ | ❌ |
| `@Async` 이벤트 | ✅ | ✅ | ❌ 앱 죽으면 증발 | ❌ | ❌ | ❌ |
| `@TransactionalEventListener(AFTER_COMMIT)` | ✅ | ✅ | ❌ 커밋후~처리전 크래시 | ❌ | ❌ | ❌ |
| DB 아웃박스 직접 | ✅ | ✅ | ✅ | 직접 | 직접 | 직접 → 브로커 재발명 |
| **Kafka** | ✅ | ✅ | ✅ 디스크 로그 | ✅ 오프셋 | ✅ 파티션키 | ✅ 그룹 |

→ 인메모리 비동기는 ③유실/④재시도/⑤순서/⑥확장을 못 준다. **유실불가 + 재처리 + 순서 + fan-out + 대용량**이
동시에 필요할 때 Kafka가 정당화된다(=오픈 폭주 티켓팅). 단 인프라/운영복잡도/중복소비(at-least-once)는 비용.

### 구조

```
pay() @Transactional
  confirm / markSold / payment.save
  publishEvent(ReservationConfirmedEvent)         // 인메모리(①과 동일)
        │ AFTER_COMMIT (커밋 성공 후에만)
        ▼
  ReservationConfirmedKafkaBridge                 // @TransactionalEventListener
        kafkaTemplate.send(topic, key=performanceId, event)
        ▼  reservation.confirmed (파티션 3)
   ┌────┴──────────┬──────────────┐
 [알림]          [정산]          [통계]
 group=notification group=settlement group=stats   // @KafkaListener, 서로 다른 그룹 → fan-out
```

- **롤백 전파 차단**: 발행을 `AFTER_COMMIT` 에 둠 → `pay()` 롤백 시 Kafka 로 안 나감. (①과 정반대: 핵심이 비핵심을 지배)
- **지연 분리**: 실제 알림/정산/통계 지연은 컨슈머 스레드를 묶을 뿐, `pay()` 응답엔 무영향.
- **fan-out**: 같은 토픽을 3개 그룹이 독립 구독 → 같은 사건을 셋 다 받음. 하나 느려도 나머지 무관.
- **파티션 키 = performanceId**: 같은 회차는 같은 파티션 → 순서보장(③에서 해부).

### 직렬화/소비 설정 (요점)
- 값: record ↔ JSON (`JsonSerializer`/`JsonDeserializer`). LocalDateTime 은 Jackson JavaTime 으로 ISO 문자열.
- `ErrorHandlingDeserializer`: 깨진(독성) 레코드가 무한 재시도로 컨슈머를 막지 않게 격리.
- `enable-auto-commit=false` + `ack-mode=record`: 처리 성공 후 커밋 → **at-least-once**(→ ③ 멱등 필요).
- 신뢰 패키지 제한: 임의 클래스 역직렬화(보안 구멍) 차단.

### 박제 테스트 — `ConfirmPostProcessingKafkaTest` (①의 SyncTest 대체)

| 테스트 | 보여주는 것 |
|---|---|
| `corePayment_committedImmediately` | pay() 반환 직후 이미 CONFIRMED/SOLD/결제1건 — **후처리를 안 기다림** |
| `postProcessing_runsAsyncOnKafkaConsumer` | 통계 누적이 pay() 이후 **나중에** 증가(Awaitility) — 별 컨슈머 비동기 처리 |

> ①의 "후처리 실패→결제 롤백"이 ②에서 구조적으로 불가능해짐 = Phase 5 before/after 증거.
> (컨슈머 실패 시 재시도/DLT·중복 대비 멱등은 ③에서)

### 실행/관찰
```
docker compose up -d redis kafka
docker exec ticketrush-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --describe --topic reservation.confirmed
# (Git Bash 면 경로 함정 → MSYS_NO_PATHCONV=1 접두 또는 PowerShell)
```

## ③ 내부 해부 — 오프셋 / 파티션 / at-least-once / 멱등

### 머릿속 그림
```
토픽(파티션 3): 파티션 = append-only 로그. 각 칸 = offset(0,1,2…)
producer key=performanceId → hash%3 → 같은 회차는 같은 파티션 → 파티션 내 순서보장(전역순서 X)
consumer group: "어디까지 읽었나"를 파티션별 committed offset 으로 기록(메시지를 지우는 게 아니라 포인터 전진)
  - lag = LOG-END-OFFSET − CURRENT-OFFSET = 밀린 양 (Phase 6 핵심 지표)
  - 다른 group 이면 offset 독립 → 같은 메시지 각자 다 받음(fan-out)
```

### 실제 관찰 (떠 있는 브로커)
```
kafka-topics.sh --describe --topic reservation.confirmed     # 파티션/리더
kafka-consumer-groups.sh --list                              # notification/settlement/stats
kafka-consumer-groups.sh --describe --group stats            # CURRENT/END/LAG (★)
kafka-console-consumer.sh --topic ... --from-beginning --property print.key=true
```
- 관찰됨: 키 1,2 가 서로 다른 파티션(P0,P2)으로 분배 = 키→파티션 실제 동작. 메시지 없는 P1 은 offset 미기록.
- `--timeout-ms` 준 console-consumer 가 끝에 `TimeoutException` = "더 올 메시지 없어 종료"(정상).

### at-least-once = 중복은 구조적 특성
우리 설정은 **처리 성공 → offset 커밋**(`enable-auto-commit=false`, `ack-mode=record`).
→ 처리는 했는데 **커밋 직전에 죽으면** 재시작 시 그 메시지를 또 받아 **중복 처리**(알림 2번).
Kafka 는 exactly-once 가 아니라 **at-least-once**. 설정 실수가 아니라 분산 메시징의 본질.
(exactly-once 도 있지만 트랜잭셔널 프로듀서/컨슈머라 비싸고 제약 큼 → 보통 at-least-once + 멱등 선택)

### 해결 = 멱등 컨슈머 (IdempotencyGuard)
```
firstSeen(scope, reservationId):  SET idem:{scope}:{id} 1 NX EX 6h
  → 처음이면 true(처리),  이미 있으면 false(건너뜀)
```
- Phase 3 분산락의 **SETNX 원자성** 재사용("검사+기록"이 한 명령이라 동시 중복도 막힘).
- scope(notification/settlement/stats) 분리: 그룹마다 독립 처리라 "알림은 했지만 정산은 아직"을 구분.
- TTL: 멱등 기록을 영원히 쌓을 순 없음 → 중복이 올 수 있는 창(재시도/리밸런스)만 덮고 자동 삭제.

### 박제 테스트
| 테스트 | 보여주는 것 |
|---|---|
| `IdempotentConsumerTest` | 같은 사건 2번 전달 → 발송 카운트 **1** (가드 없으면 2) |
| (회귀) `ConfirmPostProcessingKafkaTest` | 멱등 도입 후에도 정상 fan-out 유지 (setUp 에서 idem 키 정리) |

### 테스트 함정 메모
멱등 키는 Redis(6h TTL)에 남는데 H2 mem 은 매 실행 id 리셋 → 이전 실행 키가 새 실행을 "중복"으로 오판.
→ 테스트 setUp 에서 해당 `idem:*:reservationId` 삭제. (멱등 저장소 위생 문제를 그대로 체험)

## ④ 대안 비교 / 면접 포인트

### 1) 컨슈머 실패 → 재시도 + DLT (구현함)
```
처리 실패 → FixedBackOff(1s, 2회) 재시도(총 3회) → 그래도 실패 → reservation.confirmed.DLT 로 격리
```
- **왜**: (1) 독성 메시지가 파티션을 영구히 막는 것 방지(원본은 넘어감) (2) 실패 유실 방지(한곳에 모임) (3) 원인 수정 후 재처리(replay).
- `DefaultErrorHandler` + `DeadLetterPublishingRecoverer` 빈 1개 → Boot 가 리스너 팩토리에 자동 연결.
- 역직렬화 실패(독성 JSON)도 `ErrorHandlingDeserializer` 와 협력해 같은 경로로 DLT.
- 검증: `DltRoutingTest` — 격리 토픽에 실패 컨슈머 → 3회 시도 후 .DLT 도착(캡처 컨슈머 래치).

### 2) dual-write 문제와 Outbox (인지만, 미구현)
우리 구조: DB 커밋(AFTER_COMMIT) → Kafka send. **"커밋 성공 직후 send 실패"** 면 결제는 됐는데 후처리 사건은 유실.
DB 와 Kafka 는 한 원자 트랜잭션이 아니다(=dual-write).
- **Outbox 패턴**: 이벤트를 *결제와 같은 트랜잭션*으로 `outbox` 테이블에 INSERT(원자성 확보) → 별도 릴레이가
  폴링/CDC 로 읽어 Kafka 발행 → 성공 표시. "DB 에 적었으면 언젠가 반드시 발행"이 보장됨.
- 트레이드오프: 폴링 지연/추가 테이블/릴레이 운영. 그래서 이 학습 단계선 한계만 인지하고 보류(필요 시 도입).

### 3) at-least-once vs exactly-once
- Kafka 도 트랜잭셔널 프로듀서 + `read_committed` 로 exactly-once(EOS) 가능. 단 성능/복잡도 비용 큼.
- 실무 표준은 **at-least-once + 멱등 컨슈머**(우리 선택, ③). "중복은 오되 효과는 한 번"이 더 싸고 견고.

### 4) 순서 보장의 진실
- 보장 범위 = **파티션 내부만**. 키(performanceId)로 같은 회차를 같은 파티션에 모아야 순서 의미.
- 주의: 프로듀서 재시도 시 순서 꼬임 방지하려면 `enable.idempotence=true`(+ `max.in.flight≤5`). 전역 순서는 불가(파티션 1개로 몰면 병렬성 0).

### 5) 컨슈머 스케일링
- 한 그룹의 **동시성 상한 = 파티션 수**. 컨슈머 인스턴스 > 파티션이면 남는 컨슈머는 논다.
- 처리량 늘리려면 파티션을 늘림(단, 키-순서 분포가 바뀜). → 파티션 수 설계는 "병렬성 vs 순서"의 균형.

### 면접 Q&A 대본
- *"이벤트 발행했으니 비동기 아니에요?"* → 기본 `@EventListener` 는 동기·같은 트랜잭션. 분리는 스레드/브로커가 결정.
- *"왜 @Async 말고 Kafka?"* → 유실방지·재시도·순서·fan-out·재처리가 동시에 필요할 때. 인메모리 비동기는 앱 죽으면 증발.
- *"중복 처리 어떻게 막아요?"* → at-least-once 전제 + 멱등키(Redis SET NX). exactly-once 는 비싸서 보통 안 씀.
- *"결제와 이벤트 발행 원자성?"* → dual-write 한계 인정 → Outbox 로 해결(같은 트랜잭션에 outbox INSERT).
- *"실패 메시지는?"* → 재시도 후 DLT 격리 → 파티션 안 막힘·유실 없음·재처리 가능.
- *"순서 보장?"* → 파티션 내부만. 키로 같은 단위를 같은 파티션에. 전역 순서는 트레이드오프.

---

## Phase 5 종합 — before/after

| 항목 | ① 동기 후처리 | ②③④ Kafka |
|---|---|---|
| pay() 지연 | 후처리 합산(+330ms) | 즉시 반환(발행만) |
| 후처리 실패 영향 | **결제 롤백**(핵심 죽음) | 결제 무관, DLT 격리 |
| 유실 | 앱 죽으면 증발 | 디스크 로그 보존 |
| 중복 | — | at-least-once + 멱등으로 1회 효과 |
| 순서 | — | 파티션 키(performanceId) |
| 확장 | JVM 내부만 | 그룹별 fan-out + 파티션 스케일 |

**관통 교훈**: "핵심 트랜잭션과 비핵심 후처리의 운명을 끊어라(decouple)." 끊는 도구가 동기→@TransactionalEventListener→Kafka 로 갈수록 강해진다.

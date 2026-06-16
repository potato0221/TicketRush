# Phase 0 — 도메인 설계 + 기본 예매 플로우 (동시성 무시)

> 목표: 컨벤션 위에서 "단순 예매 1건"이 끝까지 도는 골격을 만든다.
> **동시성은 일부러 다루지 않는다.** 그래야 Phase 1에서 버그를 "재현"할 수 있다.

## 1. 도메인 모델 (ERD)

```
Member 1 ──< Reservation >── 1 Seat
   │                            │
   └──< Payment 1:1 Reservation │
                                │
Concert 1 ──< Performance 1 ──< Seat
```

| 엔티티 | 핵심 필드 | 비고 |
|---|---|---|
| Member | username, nickname | Phase 0 은 인증 생략, 식별 최소정보만 |
| Concert | title, artist, posterUrl | 공연 |
| Performance | concert, startAt, venue, **openAt** | 회차. openAt = 예매 오픈(트래픽 폭주 트리거) |
| Seat | performance, section, rowNo, seatNo, grade, price, **status** | 한정 자원. status 전이가 동시성 전쟁터 |
| Reservation | member, seat, status, expiresAt | 예매. **seat_id 유니크 제약 없음(의도)** |
| Payment | reservation(1:1), amount, status, pgTxId | 모의 PG |

## 2. 상태 머신

**Seat.status**
```
AVAILABLE ──hold()──> HELD ──markSold()──> SOLD
    ^                  │
    └──── release() ───┘   (HOLD 만료 시 회수)
```

**Reservation.status**
```
HOLD ──confirm()──> CONFIRMED
  │
  └── cancel() ──> CANCELED   (만료 포함)
```

## 3. 예매 플로우 (naive)

```
[POST /reservations]  reserve(memberId, seatId)
   1. seat 조회
   2. seat.isAvailable() 검사   ← ⚠️ 검사
   3. seat.hold() → HELD        ← ⚠️ 변경   (2~3 사이 갭이 race condition)
   4. Reservation(HOLD, expiresAt=now+holdTimeout) 저장

[POST /reservations/{id}/payment]  pay(reservationId)
   1. reservation 조회
   2. reservation.confirm(now)  → CONFIRMED (HOLD/만료 검증)
   3. seat.markSold()           → SOLD
   4. Payment(PAID, MOCK-txid) 저장
```

## 4. 의도적으로 "지금은 안 한" 것들 (Phase별 채움)

| 생략한 것 | 이유 | 채우는 Phase |
|---|---|---|
| 동시성 제어 | 버그를 먼저 재현해야 해결이 와닿음 | P1 재현 → P2 DB락 → P3 분산락 |
| `Reservation.seat_id` 유니크 제약 | 있으면 오버셀이 DB에서 막혀 재현 불가 | P2 (마지막 방어선으로 추가) |
| `Seat.@Version` | 낙관락은 P2 주제 | P2 |
| 인증(JWT/OAuth2) | 이미 숙련 영역, 동시성 학습에 마찰만 | 후순위 (필요 시) |
| HOLD 만료 자동 회수(스케줄러) | 핵심 흐름 먼저 | P2~ |
| 캐싱/대기열 | 정합성 먼저, 트래픽 제어는 그 다음 | P4 |
| 결제 후처리 비동기화 | 동기로 단순하게 시작 | P5 (Kafka) |

## 5. 핵심 설계 결정 (면접 대비 메모)

- **왜 HOLD 라는 중간 상태를 두나?** 결제에 시간이 걸리므로 좌석을 "선점"해 두되, 미결제 시 회수해 좌석이 영구 잠기는 걸 막기 위함. (바로 SOLD 로 가면 결제 실패한 좌석이 죽는다.)
- **왜 OIV(open-in-view)를 껐나?** 트랜잭션 경계 밖에서 지연로딩이 일어나는 걸 막아, "어디까지가 트랜잭션인지"를 명확히 하기 위함. 동시성/락 학습에서 트랜잭션 범위가 모호하면 분석이 어렵다. 대신 컨트롤러 DTO 변환에서 LAZY 필드를 건드리면 예외 → 필요한 곳은 fetch join(PerformanceRepository) 또는 `getId()`만 접근(프록시 초기화 안 됨)으로 해결.
- **왜 좌석을 "재고 카운트"가 아니라 "지정석 1행"으로 모델링?** 카운트 감소(-1)보다 "한 좌석 row 의 점유"가 race 가 눈에 더 잘 보이고, 검증(성공 예매 수 == 1)이 깔끔하다.

## 6. API 목록

| Method | Path | 설명 |
|---|---|---|
| GET | /api/v1/concerts | 공연 목록 |
| GET | /api/v1/concerts/{id}/performances | 회차 목록 |
| GET | /api/v1/performances/{id}/seats | 좌석 전체 |
| GET | /api/v1/performances/{id}/seats/available-count | 잔여 좌석 수 |
| POST | /api/v1/reservations | 좌석 점유(HOLD) |
| POST | /api/v1/reservations/{id}/payment | 결제(CONFIRM) |
| GET | /api/v1/reservations?memberId= | 내 예매 목록 |
| GET | /api/v1/reservations/{id} | 예매 상세 |

## 7. 다음(Phase 1)에서 할 일

`reserve()` 의 2~3 갭을 노려, **같은 좌석에 100명 동시 예매** → 성공 예매가 2건 이상 생기는 걸
테스트로 캡처한다. "성공 == 1" 이 깨지는 그 순간이 이 프로젝트의 시작점.

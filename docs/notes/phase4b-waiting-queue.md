# Phase 4B — 대기열(Waiting Queue, 입장 제어)

> 4A 캐싱은 **읽기** 폭주를 막았다. 4B는 **쓰기(예매)** 폭주를 막는다.
> 락은 "한 좌석 1명"을 보장하지만, "시스템에 동시에 몇 명 들이느냐"는 안 막는다 → 오픈 순간 전원이 락/DB로 돌진.
> ① 입장 제어 없이 동시진입 무제한 재현 → ② Redis 대기열 게이트 → ③ 슬롯 누수 함정 → ④ lease 로 자동 회수.

## 한 줄 본질
- 대기열 = **admission control(입장 제어)**. "동시에 처리계로 들어가는 수"를 상수(LIMIT)로 묶는다.
- 락이 자원 단위 직렬화라면, 대기열은 **시스템 단위 동시성 상한** + **공정성(순번)**.

## 결과 (테스트로 박제)
| 단계 | 시나리오 | peak 동시진입 | 비고 |
|---|---|---|---|
| ① 제어 없음 | 50명 동시 예매 | **50** (== 요청수) | 상한 없음 |
| ② 게이트 | 50명, 정원 10 | **≤ 10** | 전원 결국 통과(굶음 없음) |
| ③ 슬롯 누수 | 유령이 정원 점유 | — | 새 사람 **영구 차단** |
| ④ lease | 유령 + TTL | — | lease 후 **자동 회수→입장** |

테스트: `ReservationBurstTest`(①), `WaitingQueueTest`(②: 정원/FIFO순번/FIFO입장), `WaitingQueueLeaseRecoveryTest`(③→④).

## 자료구조 (Redis 3키, 회차별)
| 키 | 타입 | 역할 |
|---|---|---|
| `wq:seq:{perf}` | INCR 카운터 | 순번 발급(단조 증가) |
| `wq:wait:{perf}` | ZSET (score=seq) | 대기 줄. score 작을수록 먼저 = FIFO |
| `wq:admitted:{perf}` | ZSET (score=만료시각) | 입장자. 비만료 수 ≤ LIMIT |

## 입장 판정 = Lua 원자 스크립트 (핵심)
```lua
ZREMRANGEBYSCORE admitted 0 now      -- ① 만료된 유령 슬롯 청소
front = ZRANGE wait 0 0
if front[1] ~= me then return 0 end  -- ② 내가 맨 앞이 아니면 대기 (★FIFO)
if ZCARD admitted >= LIMIT then return 0 end  -- ③ 정원 꽉 차면 대기 (★동시성 상한)
ZREM wait me;  ZADD admitted (now+lease) me;  return 1
```
- **한 번에 원자적**이라: 청소·front검사·정원검사·입장이 끼어듦 없이 일어난다.
- `front == me` → **엄격 FIFO 입장**. ZCARD 검사 → **동시성 ≤ LIMIT**. 둘을 동시에 보장.

## ★ 실무 버그: "뒷번호가 앞번호보다 먼저 입장"
실제 티켓팅에서 자주 터지는 새치기 버그. 원인은 보통:
- 순번은 보여주면서 **입장은 "슬롯 빌 때 폴링 먼저 한 놈"**(순서 무시)으로 구현
- 큐를 여러 노드로 샤딩 / score 충돌 / 클라 폴링 레이스
→ 우리 설계는 `front == me` 원자 판정이라 **뒷번호는 앞번호를 절대 못 앞지른다**(정원 빈 자리도 앞번호 차지).
회귀가드: `WaitingQueueTest.admission_isStrictlyFifo_noCutting`.

## ③→④ 슬롯 누수 → lease (Phase 3 재사용)
- **문제**: 입장자가 `leave()` 못 하고 사라지면(브라우저 닫기/크래시) admitted 에 유령으로 영원히 남아 정원을 막음 → 데드락. (Phase 3 "TTL 없는 락 = 데드락"과 동형)
- **해결**: 입장에 **lease(TTL)**. score=만료시각으로 넣고, 입장 판정 때 만료분 자동 청소.
  - leave 정상 호출 → 즉시 반납. 사라짐 → lease 후 자동 회수.
  - trade-off: lease 가 너무 짧으면 정상 사용자가 결제 중 슬롯 뺏김 / 너무 길면 누수 회복 느림. (Phase 3 watchdog 의 "작업>TTL" 딜레마와 같은 고민 → 실서비스는 heartbeat 갱신)

## 면접 포인트
- 락 vs 대기열: 락=자원당 1명(정합성), 대기열=시스템 동시성 상한+공정성(가용성/보호). **둘은 보완재.**
- FIFO 보장 = "맨 앞만 입장" 원자 판정. 순번 표시만으론 새치기 못 막음.
- 슬롯 누수 = leave 누락 → TTL/heartbeat 로 회수(락 데드락과 같은 처방).
- 폴링 herd: 수만 명이 순번을 짧은 주기로 폴링하면 Redis QPS 폭증 → 폴링 간격↑, 순번 변화 시에만 push(SSE/WebSocket), 또는 "예상 대기시간"만 간헐 제공.

## 못 다룬 것 / 대안
- **폴링 → 푸시**: 순번 알림을 SSE/WebSocket 으로(폴링 herd 완화).
- **heartbeat lease 갱신**: 결제 중인 정상 사용자는 주기적 갱신으로 슬롯 유지(Redisson watchdog 과 같은 발상).
- **토큰 버킷/유량 제어**: 입장 속도 자체를 rate limit.
- **Kafka 큐(Phase 5 복선)**: 입장 이벤트를 메시지로 흘려보내 처리계와 비동기 분리.

## Phase 4 정리 (4A+4B)
| | 막는 것 | 도구 |
|---|---|---|
| 4A 캐싱 | 읽기 폭주(좌석맵/잔여수 DB 직격) | @Cacheable + 커밋후 evict |
| 4B 대기열 | 쓰기 폭주(동시 입장 수) | ZSET 순번 + 정원 게이트 + lease |

→ 다음 Phase 5: **Kafka** 로 예매 후처리(결제확정/알림/정산)를 비동기 이벤트로 분리.
</content>

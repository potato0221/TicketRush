# TicketRush — 선착순 티켓팅 플랫폼

> **백엔드 동시성·트래픽 처리 학습용 포트폴리오 프로젝트.**
> 같은 "좌석 예매" 한 기능을, 단계(Phase)마다 더 단단하게 만들며
> 동시성 제어 → Redis(분산락·캐시·대기열) → Kafka(비동기) → 부하테스트·모니터링 → 통합테스트를 익힌다.

## 한 줄 서사
> 동시 100요청에서 **오버셀(중복 예매) 발생** → DB락/분산락으로 **0건**,
> 캐시·대기열·Kafka로 확장하고, **k6 부하테스트 + Grafana 수치로 증명**한다.
>
> **학습 방식**: 개념마다 ①없이 만들어 문제를 터뜨림 → ②도입해 해결 → ③내부 해부 → ④대안/면접.
> 매 Phase 학습노트([`docs/notes/`](docs/notes/))를 남겨 트러블슈팅·면접 대본으로 전환.

## 기술 스택
- **Java 21, Spring Boot 3.4, Gradle**
- **JPA + QueryDSL**, H2(로컬) / PostgreSQL(배포)
- **Redis**(Lettuce + Redisson) — 분산락·캐시·대기열·멱등키
- **Kafka**(spring-kafka, KRaft) — 비동기 후처리·DLT
- **Prometheus + Grafana + Micrometer** — 메트릭·대시보드
- **k6** — 부하테스트 / **Testcontainers** — 통합테스트

## 아키텍처
```
            클라이언트 (Swagger / k6)
                     │
   [대기열 게이트] AdmissionInterceptor — Redis ZSET 동시입장 정원 제한(FIFO+lease)
                     │ (입장 자격자만 통과)
              ┌──────▼───────┐
              │ Spring Boot  │  예매 API (JPA/QueryDSL)
              └──┬────────┬──┘
   분산락(Redisson)│        │캐시(@Cacheable)
            ┌─────▼──┐  ┌──▼─────┐
            │ Redis  │  │ H2/PG  │ ← UNIQUE(seat) + @Version = 정합성 최후방어
            └────────┘  └────────┘
   결제확정 → ReservationConfirmedEvent  (@TransactionalEventListener AFTER_COMMIT)
                     │
                ┌────▼────┐   key=performanceId(파티션 순서보장)
                │  Kafka  │── fan-out(groupId별) ─┬─ 알림 consumer
                └─────────┘                       ├─ 정산 consumer   멱등(Redis SET NX)
                  실패 → 재시도3회 → .DLT          └─ 통계 consumer   / 처리실패시 DLT 격리

   관측: 앱(Actuator/Micrometer) ──pull──▶ Prometheus ──query──▶ Grafana
```

## 핵심 결과 (수치로 증명)

| 시나리오 | 조건 | p95 | p99 | throughput | error |
|---|---|---|---|---|---|
| 좌석조회 (300 VU) | **캐시 ON** | **4.9ms** | 7.9ms | 316 rps | 0.00% |
| 좌석조회 (300 VU) | 캐시 OFF | _측정 예정_ | | | |
| 예매폭주 (500 rps, 좌석 100) | redisson 분산락 | 4.87s* | | — | 98% seat-unavailable** |

- *예매폭주 p95 4.87s = 같은 좌석에 몰린 요청이 **분산락 큐에서 직렬화 대기**(락대기 p95 ≈ 1.76s). 성공자만 보면 p95 253ms.
  → "극한 경합에서 락이 꼬리지연을 폭발시킨다" = **대기열(동시입장 제한)의 필요성**을 수치로.
- **좌석 100개뿐이라 ~100건만 성공, 나머지는 정상적으로 `seatNotAvailable`(서버 에러 0).
- 동시성 정합성: `ExecutorService(100 threads)` 동시 예매 → **성공 == 1** (락 4종 회귀 가드 통과).

## Phase 로드맵 (각 Phase = 4단계 사이클 + 학습노트)

| Phase | 개념 | 무엇을 증명/해결했나 | 노트 |
|---|---|---|---|
| **0** ✅ | 골격 | 기본 예매(HOLD→CONFIRM→모의결제), 의도적 naive | [phase0](docs/notes/phase0-domain-design.md) |
| **1** ✅ | 오버셀 재현 | read-modify-write race로 한 좌석 2명 판매를 테스트로 박제 | [phase1](docs/notes/phase1-overselling-reproduce.md) |
| **2** ✅ | DB 락 | 비관(FOR UPDATE)·낙관(@Version+재시도)으로 success=1, 한계 체감 | [phase2](docs/notes/phase2-db-lock.md) |
| **3** ✅ | Redis 분산락 | SETNX→Lua→Redisson(watchdog), 멀티 인스턴스 race 돌파, 함정3종 | [phase3](docs/notes/phase3-distributed-lock.md) |
| **4A** ✅ | 캐싱 | @Cacheable로 DB직격 30→1, stale→커밋후 evict | [phase4a](docs/notes/phase4a-cache.md) |
| **4B** ✅ | 대기열 | Redis ZSET FIFO+정원, Lua 원자 입장판정, lease 자동회수 | [phase4b](docs/notes/phase4b-waiting-queue.md) |
| **5** ✅ | Kafka 비동기 | 동기후처리 롤백전파 → AFTER_COMMIT+Kafka fan-out, 멱등, 재시도/DLT | [phase5](docs/notes/phase5-kafka-async.md) |
| **6** ✅ | 부하/모니터링 | Actuator→Prometheus→Grafana, k6 시나리오, 커스텀 메트릭 | [phase6](docs/notes/phase6-loadtest-monitoring.md) |
| **7** 🔶 | 테스트/배포 | Testcontainers 통합테스트 ✅ / 배포 산출물·AWS는 보류 | [phase7](docs/notes/phase7-test-deploy.md) |

**관통 교훈**: "TTL→자동복구"(락 데드락·큐 슬롯누수) · "정합성 최종책임은 DB"(@Version·캐시evict) ·
"핵심 트랜잭션과 비핵심 후처리의 운명을 끊어라"(동기→Kafka).

## 실행 방법

### 1) 인프라 (Docker Desktop)
```bash
docker compose up -d redis kafka prometheus grafana
docker compose ps   # 모두 healthy 확인
```
- Redis :6379 · Kafka :9092 · Prometheus :9090 · Grafana :3000(admin/admin)

### 2) 앱 (IntelliJ)
1. 프로젝트 열기 → Gradle sync(QueryDSL Q타입 생성) → `TicketRushApplication` 실행
2. 기동 시 시드 자동 생성(회원 200, 공연 1, 회차 1, 좌석 100)
3. 확인: Swagger http://localhost:8080/swagger-ui.html · 메트릭 http://localhost:8080/actuator/prometheus

### 3) 빠른 예매 (Swagger)
`GET /api/v1/performances/1/seats` → `POST /api/v1/reservations {memberId,seatId}`(HOLD)
→ `POST /api/v1/reservations/{id}/payment`(CONFIRMED) → `GET .../available-count`(99)

### 4) 테스트
```bash
./gradlew test                 # 동시성/캐시/대기열/Kafka 등 (redis·kafka 기동 필요)
# Testcontainers 통합테스트는 로컬 인프라 불필요(자체 기동, Docker만):
./gradlew test --tests "com.ll.ticketrush.integration.ContainerIntegrationTest"
```

### 5) 부하테스트 (k6) — [docs/loadtest](docs/loadtest/README.md)
```bash
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < docs/loadtest/seat-read.js
```

## 패키지 구조 (domain / global / standard)
```
com.ll.ticketrush
├─ domain/   concert(concert·performance), seat, reservation, payment, member,
│            waitingqueue(대기열), notification·settlement·stats(Kafka 후처리)
├─ global/   app(CustomProperties), jpa, rsData, exceptions, web(인터셉터),
│            redis(분산락·멱등), kafka(브리지·토픽·에러핸들러)
└─ standard/ util
```

## 진행 메모
- Phase 6 ⑤(캐시 OFF before/after 측정)·README 표 캐시OFF 행은 1회 k6 측정으로 채움 — 방법은 [docs/loadtest/README.md](docs/loadtest/README.md).
- 배포(Dockerfile·CI·EC2)는 산출물 작성 후 취업 막바지에 기동 예정. **0원 가드**: 관리형 Kafka(MSK)·ElastiCache 금지, EC2 프리티어 1대에 docker-compose 자체호스팅.

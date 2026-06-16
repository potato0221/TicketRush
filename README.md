# TicketRush — 선착순 티켓팅 플랫폼

> **백엔드 동시성·트래픽 처리 학습용 포트폴리오 프로젝트.**
> 같은 "좌석 예매" 한 기능을, 단계(Phase)마다 더 단단하게 만들며
> 동시성 제어 → Redis(분산락·캐시·대기열) → Kafka(비동기) → 부하테스트·모니터링을 익힌다.

## 한 줄 서사 (목표)
> 동시 100요청에서 **오버셀(중복 예매) N건 발생** → 락/분산락으로 **0건**,
> 그 과정을 k6 부하테스트와 Grafana 수치로 증명한다.

## 기술 스택
- Java 21, Spring Boot 3.4, Gradle
- JPA + QueryDSL, H2(로컬) / PostgreSQL(배포)
- (Phase별 추가) Redis, Redisson, Kafka, Prometheus/Grafana, k6, Testcontainers

## 패키지 구조 (domain / global / standard)
```
com.ll.ticketrush
├─ domain/   concert(concert·performance), seat, reservation, payment, member
├─ global/   app(CustomProperties·AppEnv), jpa, rsData, msg, exceptions, init
└─ standard/ (공용 유틸 — 필요 시)
```

## 실행 방법 (로컬, IntelliJ)
1. IntelliJ 로 프로젝트 열기 → Gradle sync (QueryDSL Q타입 생성됨)
2. `TicketRushApplication` 실행
3. 기동 시 시드 데이터 자동 생성 (회원 200, 공연 1, 회차 1, 좌석 100)
4. 확인:
   - Swagger UI : http://localhost:8080/swagger-ui.html
   - H2 콘솔   : http://localhost:8080/h2-console
     (JDBC URL `jdbc:h2:./data/ticketrush;MODE=PostgreSQL`, user `sa`)

### 빠른 예매 시나리오 (Swagger)
1. `GET /api/v1/concerts` → 공연 확인
2. `GET /api/v1/performances/1/seats` → 좌석 목록(전부 AVAILABLE)
3. `POST /api/v1/reservations` `{ "memberId": 1, "seatId": 1 }` → HOLD
4. `POST /api/v1/reservations/1/payment` → CONFIRMED + 좌석 SOLD
5. `GET /api/v1/performances/1/seats/available-count` → 99

## Phase 로드맵
- [x] **Phase 0** — 골격 + 기본 예매(동시성 무시)
- [ ] **Phase 1** — 오버셀 버그 재현(동시성 테스트)
- [ ] **Phase 2** — DB 락(낙관/비관)
- [ ] **Phase 3** — Redis 분산락
- [ ] **Phase 4** — Redis 캐싱 + 대기열
- [ ] **Phase 5** — Kafka 비동기 후처리
- [ ] **Phase 6** — k6 부하테스트 + Prometheus/Grafana
- [ ] **Phase 7** — 테스트 보강 + AWS 배포

학습 노트: [`docs/notes/`](docs/notes/)

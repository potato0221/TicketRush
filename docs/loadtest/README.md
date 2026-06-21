# 부하테스트 (k6) — Phase 6

같은 시나리오를 **Phase 구현 전/후**로 돌려 수치를 비교하는 게 목적. (README 간판 = before/after 표)

## 준비
1. 앱 실행(IntelliJ, `dev` 프로필) — 회차 id=1, 좌석 100석 자동 시드.
2. 인프라: `docker compose up -d redis kafka prometheus grafana`.
3. k6 — 둘 중 하나:
   - 네이티브: `winget install k6` (또는 choco/scoop) → `k6 run docs/loadtest/seat-read.js`
   - 도커(설치 불필요): 아래 명령. 앱이 호스트라 `host.docker.internal` 로 가리킨다.

## 실행

```bash
# 간판: 좌석 조회 (캐시 효과 측정)
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < docs/loadtest/seat-read.js

# 예매 폭주 (락 경합) — 1회성(좌석 소진). lockType 바꿔 비교 가능
docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 -e LOCK_TYPE=redisson grafana/k6 run - < docs/loadtest/reserve-burst.js
```

## 읽는 법 (k6 요약)
- `http_req_duration` ... `p(95)`, `p(99)` — 응답시간 백분위 (★평균 말고 이걸 본다)
- `http_reqs` ... `rate` — 초당 처리량(throughput)
- `http_req_failed` — 에러율
- `✓/✗ checks` — 우리가 건 검증(상태코드 등) 통과율
- 맨 끝 `thresholds` ✓/✗ — SLA 통과 여부

## before/after 측정 방법 (캐시 토글로 간단히)
캐시 효과는 **토글만 끄고/켜고** 같은 스크립트를 돌려 비교한다(git 체크아웃 불필요).

```
# BEFORE — 캐시 OFF 로 앱 실행 (IntelliJ Run config Program arguments 또는 CLI)
#   --custom.cache.enabled=false
# 앱 재시작 → seat-read.js 실행 → p95/throughput 기록 (캐시 OFF)

# AFTER — 캐시 ON(기본값) 로 앱 실행 → seat-read.js → 기록 (캐시 ON)
```
> (다른 Phase 효과는 그 커밋 전/후 체크아웃해 같은 스크립트를 돌리는 "git 타임머신"으로.)

| 시나리오 | 구현 | p95 | p99 | throughput | error |
|---|---|---|---|---|---|
| 좌석조회(300VU) | 캐시 OFF | | | | |
| 좌석조회(300VU) | 캐시 ON (4A) | 4.9ms | 7.9ms | 316.9 rps | 0.00% |
| 예매폭주 | redisson | | | | |

> 측정 메모(캐시 ON): avg 2.83ms / med 2.46ms / **max 3.62s(콜드스타트 1건 outlier — p99 안 흔듦)**.
> throughput 은 `sleep(1)` think time 에 묶인 값(offered load)이지 서버 한계 TPS 가 아님.

(표는 실제 측정값으로 채운다 → README 최상단으로 승격)

## 주의
- `reserve-burst` 는 좌석을 HELD 로 소진 → 재측정 전 앱 재시작 필요.
- Grafana(`localhost:3000`)에서 같은 시각의 p95/락대기/JVM 을 함께 보면 병목 진단이 쉽다.

# Phase 6 — 부하테스트(k6) + 모니터링(Prometheus/Grafana)

> 한 줄: **"맞다(정합성)"를 넘어 "빠르다·안정적이다"를 수치로 증명한다.** before/after 표가 README 간판.

## ① 왜 부하테스트인가
- 단위 테스트(`ReservationConcurrencyTest`)는 **정합성**(success=1)을 보지 성능을 안 본다.
- 진짜 부하(수백 VU 지속)를 줘야 병목(커넥션풀/GC/Redis RTT/락대기)이 드러난다.
- **측정 4지표**: throughput(rps) / **p50·p95·p99 latency** / error rate / 자원.
  - ★평균·최댓값이 아니라 **p95·p99**를 본다. "평균은 아무도 경험하지 않는 숫자", max 1건 outlier에 휘둘리면 오판.

## ② 모니터링 파이프라인 (pull 모델)
```
앱(Actuator+Micrometer /actuator/prometheus) ←긁기(5s)← Prometheus(시계열 저장) ←쿼리← Grafana(그래프)
```
- Micrometer = 지표 수집 추상화(코드는 Micrometer만 의존 → 백엔드 교체 자유). registry-prometheus가 Prometheus 포맷으로 노출.
- Prometheus가 **앱을 긁는다(pull)**. 앱은 노출만. 컨테이너→호스트앱은 `host.docker.internal:8080`.
- `management.metrics.distribution`으로 `http.server.requests` 히스토그램/백분위/SLO 버킷 발행 → p95/p99 그래프 가능.

## ③ k6 부하 시나리오 (`docs/loadtest/`)
- `seat-read.js` — 읽기전용 반복측정(★캐시 before/after 간판). stages로 0→100→300 VU.
- `reserve-burst.js` — `ramping-arrival-rate`로 초당 도착률(부하율) 직접 통제 = 오픈 폭주 모사. 좌석 100개라 1회성.
- 실행: `docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < ...`

### 측정값 (좌석조회 300VU, 캐시 ON)
| 구현 | p95 | p99 | throughput | error |
|---|---|---|---|---|
| 캐시 ON (4A) | 4.9ms | 7.9ms | 316.9 rps | 0.00% |
- 해석: `@Cacheable`이라 DB+DTO 거의 안 거치고 Redis 즉답 → 300VU에도 p99 8ms·에러 0.
- `max=3.62s`는 콜드스타트 1건 outlier(평균·p99 안 흔듦) = "p95/p99를 보는 이유"의 산 증거.
- throughput은 `sleep(1)` think time에 묶인 offered load이지 서버 한계 TPS 아님(한계 보려면 think time 제거).
- before(캐시 OFF) 측정: git 히스토리를 타임머신으로 — Phase 4A 직전 커밋 체크아웃→앱 재시작→같은 스크립트.

## ④ 커스텀(비즈니스) 메트릭
기술 지표(HTTP/JVM) 외에 **도메인 지표**를 직접 심는다. Micrometer 3종 도구:
| 도구 | 성격 | 우리 적용 |
|---|---|---|
| **Counter** | 단조 증가 | `ticketrush.reservation.total{result,reason}` — 예매 성공/실패(원인별) |
| **Timer** | 시간 분포 | `ticketrush.reservation.lock.wait` — Redisson 락 획득 대기(경합 지표) |
| **Gauge** | 현재값(폴링) | `ticketrush.queue.waiting` / `.admitted{performance}` — 대기열 길이/입장자 수 |

- Counter/Timer는 `ReservationService.reserveWithRedissonLock`에 심음(성공/실패 분기 + 락 tryLock 구간 타이밍).
- Gauge는 Prometheus가 긁을 때마다 함수 호출해 "그 순간 값"을 읽음(폴링형). 회차별 1회 등록(가드 Set).
  obj를 `this`(싱글톤)로 둬 GC로 게이지가 사라지지 않게 함.
- 활용: Grafana에서 `rate(ticketrush_reservation_total{result="fail"}[1m])`(실패율 급증 감지),
  `histogram_quantile(0.95, ...lock_wait...)`(락 대기 p95), `ticketrush_queue_waiting`(대기 인원 추이).

## ⑤ Phase별 before/after (작성중)
동일 시나리오를 각 최적화 전/후로 재측정해 표로. (캐시/락/비동기의 가치를 수치로 → README 최상단)

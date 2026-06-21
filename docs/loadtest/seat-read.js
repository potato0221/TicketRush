// Phase 6 — 좌석 조회 부하 시나리오 (★간판: 캐시 before/after 측정용)
//
// 읽기 전용이라 몇 번을 돌려도 상태가 안 바뀐다 → "동일 시나리오 반복 측정"에 딱.
// 캐시 OFF(Phase 3 이전 커밋)와 ON(Phase 4A 이후)에서 각각 돌려 p95/throughput 을 비교한다.
//
// 실행(네이티브 k6):   k6 run docs/loadtest/seat-read.js
// 실행(도커, 설치불필요): docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < docs/loadtest/seat-read.js
import http from 'k6/http';
import { check, sleep } from 'k6';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const PERF = __ENV.PERFORMANCE_ID || '1';

export const options = {
  // VU(가상 유저)를 시간에 따라 늘렸다 줄이는 부하 프로필
  stages: [
    { duration: '30s', target: 100 },  // 30초간 0→100 VU 램프업
    { duration: '1m',  target: 100 },  // 100 VU 유지(정상 부하)
    { duration: '30s', target: 300 },  // 300 VU 로 급증(오픈 직후 스파이크)
    { duration: '1m',  target: 300 },  // 300 VU 유지(고부하)
    { duration: '20s', target: 0 },    // 램프다운
  ],
  // 통과/실패 기준(SLA). 미달이면 k6 가 비정상 종료코드로 "실패"를 알린다.
  thresholds: {
    http_req_duration: ['p(95)<500', 'p(99)<1000'],  // 95% 0.5초·99% 1초 이내
    http_req_failed:   ['rate<0.01'],                // 에러율 1% 미만
  },
};

export default function () {
  // 좌석 전체 조회 (캐시 대상)
  const seats = http.get(`${BASE}/api/v1/performances/${PERF}/seats`, { tags: { name: 'seats' } });
  check(seats, { 'seats 200': (r) => r.status === 200 });

  // 잔여 좌석 수 (캐시 대상)
  const count = http.get(`${BASE}/api/v1/performances/${PERF}/seats/available-count`, { tags: { name: 'available-count' } });
  check(count, { 'count 200': (r) => r.status === 200 });

  sleep(1);  // 유저가 1초 생각 후 다음 조회(think time)
}

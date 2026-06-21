// Phase 6 — 예매 오픈 폭주 시나리오 (락 경합·임계구역 직렬화 관찰용)
//
// 좌석은 100석뿐이라 "성공 예매"는 최대 100건이고 나머지는 seatNotAvailable 로 실패한다.
// → 이 시나리오는 처리량보다 "고경합에서 분산락 임계구역이 어떻게 직렬화되고 지연이 어떻게 늘어나는가"를 본다.
// ※ 한 번 돌리면 좌석이 HELD 로 소진된다(일회성). 재측정하려면 앱 재시작(ddl-auto=create 로 재시드).
//
// 실행(도커): docker run --rm -i -e BASE_URL=http://host.docker.internal:8080 grafana/k6 run - < docs/loadtest/reserve-burst.js
import http from 'k6/http';
import { check } from 'k6';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const LOCK = __ENV.LOCK_TYPE || 'redisson';  // redisson | distributed | pessimistic | local 비교 가능

export const options = {
  scenarios: {
    open_spike: {
      // ramping-arrival-rate: VU 수가 아니라 "초당 도착 요청 수(부하율)"를 직접 통제 → 오픈 폭주를 사실적으로 모사
      executor: 'ramping-arrival-rate',
      startRate: 50,
      timeUnit: '1s',
      preAllocatedVUs: 200,
      maxVUs: 500,
      stages: [
        { duration: '10s', target: 50 },   // 초당 50건
        { duration: '20s', target: 500 },  // 초당 500건까지 급증
        { duration: '10s', target: 0 },
      ],
    },
  },
  thresholds: {
    // 고경합이라 지연이 큰 게 정상 → 느슨하게. 5xx(서버 에러)만 강하게 제한
    http_req_duration: ['p(95)<2000'],
    'http_req_failed{expected_response:true}': ['rate<0.01'],
  },
};

export default function () {
  const memberId = Math.floor(Math.random() * 200) + 1;  // 1..200
  const seatId   = Math.floor(Math.random() * 100) + 1;  // 1..100

  const res = http.post(
    `${BASE}/api/v1/reservations/concurrent?lockType=${LOCK}`,
    JSON.stringify({ memberId, seatId }),
    { headers: { 'Content-Type': 'application/json' } },
  );

  // 201(선점 성공) 또는 4xx(이미 점유됨)은 "정상". 5xx(서버 터짐)만 실패로 본다.
  check(res, { 'no server error (<500)': (r) => r.status < 500 });
}

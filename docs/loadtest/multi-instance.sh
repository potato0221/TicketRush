#!/usr/bin/env bash
# Phase 3 ⑤ — 멀티 인스턴스(8080+8081) 동시 예매 검증.
#
# 같은 좌석 하나에, 두 인스턴스로 번갈아 동시 예매를 쏜다.
# 분산락이면 프로세스 경계를 넘어 직렬화되어 "성공 1건" 이어야 한다.
#
# 사전 준비:
#   1) docker compose up -d redis
#   2) 앱 인스턴스 2개 기동 (아래 README/대화 참고): 8080(시드), 8081
#   3) 새 좌석 id 확인 (기동 로그의 InitData seat id, 보통 1)
#
# 사용:
#   bash multi-instance.sh [lockType] [seatId] [count]
#     lockType : redisson(기본) | distributed | local | pessimistic
#     seatId   : 노릴 좌석 (기본 1)
#     count    : 동시 요청 수 (기본 50, 시드 회원 200명 내)
#
# 실행 위치: 앱이 뜬 호스트에서 localhost 로 접근 가능한 셸
#   - Windows Git Bash 권장 (앱이 Windows JVM 이므로 localhost 확실)
#   - WSL 은 mirrored 네트워킹이어야 localhost 로 Windows 포트 접근 가능

set -u
LOCK_TYPE="${1:-redisson}"
SEAT_ID="${2:-1}"
COUNT="${3:-50}"
PORTS=(8080 8081)
TMP="$(mktemp -d)"

echo "════════════════════════════════════════════"
echo " 멀티 인스턴스 동시 예매"
echo "  lockType=$LOCK_TYPE  seat=$SEAT_ID  요청=$COUNT  인스턴스=${PORTS[*]}"
echo "════════════════════════════════════════════"

for i in $(seq 1 "$COUNT"); do
  PORT=${PORTS[$((i % 2))]}     # 8080 / 8081 번갈아
  MEMBER=$i                     # 회원 1..count
  curl -s -o "$TMP/$i.json" \
    -X POST "http://localhost:$PORT/api/v1/reservations/concurrent?lockType=$LOCK_TYPE" \
    -H 'Content-Type: application/json' \
    -d "{\"memberId\":$MEMBER,\"seatId\":$SEAT_ID}" &
done
wait

# 응답 본문에 좌석 점유 성공(HOLD)이 찍힌 건수
SUCCESS=$(grep -l 'HOLD' "$TMP"/*.json 2>/dev/null | wc -l | tr -d ' ')
echo "─────────────────────────────"
echo " 성공(좌석 점유) 건수 : $SUCCESS"
echo "  → 분산락(redisson/distributed)이면 1 이어야 정상"
echo "  → local/pessimistic 도 우리 도메인선 DB @Version 덕에 보통 1 (단 local 은 두 인스턴스 로그가 겹침)"
echo "─────────────────────────────"
rm -rf "$TMP"

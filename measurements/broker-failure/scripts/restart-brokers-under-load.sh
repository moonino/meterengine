#!/usr/bin/env bash
# 상시 부하를 거는 동안 Kafka 브로커를 차례로 전부 재시작하고, 그동안 실패한 요청을 센다.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "사용법: $0 <실행 이름>" >&2
  exit 1
fi
RUN_ID="$1"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
# 브로커 세 대가 사이를 두고 차례로 다시 뜨는 시간(약 90초)보다 길게 건다.
LOAD_SECONDS=240
# 재시작 전의 평상시 구간을 결과에 남기려고 부하를 먼저 걸고 기다린다.
SECONDS_BEFORE_RESTART=20
RESTART_TIMEOUT=300s

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"

BASE_URL="${BASE_URL:-http://localhost:28080}" \
  "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2>/dev/null &
load=$!

sleep "$SECONDS_BEFORE_RESTART"
started=$(date +%s)
kubectl -n "$NAMESPACE" rollout restart statefulset/kafka >/dev/null
kubectl -n "$NAMESPACE" rollout status statefulset/kafka --timeout="$RESTART_TIMEOUT" >/dev/null
echo "재시작에 걸린 시간 $(( $(date +%s) - started ))초 (부하 시작 뒤 ${SECONDS_BEFORE_RESTART}초에 시작)"
wait "$load"

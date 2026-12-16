#!/usr/bin/env bash
# Compose 환경에서 상시 부하를 거는 동안 backend 컨테이너를 새로 띄우고, 그동안 실패한 요청을 센다.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "사용법: $0 <실행 이름>" >&2
  exit 1
fi
RUN_ID="$1"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
# 1일 차 기준선 데이터가 든 meterengine-baseline 프로젝트를 건드리지 않게 프로젝트를 따로 쓴다.
COMPOSE_PROJECT=meterengine-restart
COMPOSE_FILE="$REPOSITORY/measurements/local-baseline/compose.yml"
BASE_URL=http://localhost:18080
LOAD_SECONDS=90
# 새로 띄우기 전의 평상시 구간을 결과에 남기려고 부하를 먼저 걸고 기다린다.
SECONDS_BEFORE_RECREATE=35

BASE_URL="$BASE_URL" "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2>/dev/null &
load=$!

sleep "$SECONDS_BEFORE_RECREATE"
started=$(date +%s)
docker compose -p "$COMPOSE_PROJECT" -f "$COMPOSE_FILE" up -d --force-recreate backend >/dev/null 2>&1
until [ "$(curl -s -o /dev/null -m 1 -w '%{http_code}' "$BASE_URL/actuator/health" || true)" = "200" ]; do
  sleep 0.5
done
echo "새로 띄우기에 걸린 시간 $(( $(date +%s) - started ))초 (부하 시작 뒤 ${SECONDS_BEFORE_RECREATE}초에 시작)"
wait "$load"

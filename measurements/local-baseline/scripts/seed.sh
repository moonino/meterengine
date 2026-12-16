#!/usr/bin/env bash
# 이벤트를 수집 API로 넣고, 컨슈머가 전부 저장할 때까지 기다린다.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <실행 이름> <넣을 이벤트 수>" >&2
  exit 1
fi
RUN_ID="$1"
TOTAL_EVENTS="$2"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
STORE_WAIT_SECONDS=1800

source "$HERE/scripts/target.sh"

event_count() {
  docker compose -f "$HERE/compose.yml" exec -T postgres \
    psql -U meterengine -d meterengine -Atc 'SELECT count(*) FROM event'
}

expected=$(( $(event_count) + TOTAL_EVENTS ))
mkdir -p "$HERE/k6/results"
(cd "$HERE/k6" && RUN_ID="$RUN_ID" TOTAL_EVENTS="$TOTAL_EVENTS" SENDERS="${SENDERS:-8}" k6 run --quiet seed-events.js)

for ((waited = 0; waited < STORE_WAIT_SECONDS; waited += 2)); do
  stored=$(event_count)
  if [ "$stored" -eq "$expected" ]; then
    echo "저장된 이벤트 수 $stored"
    exit 0
  fi
  sleep 2
done
echo "저장된 이벤트 수가 맞지 않는다: 기대 $expected, 실제 $stored" >&2
exit 1

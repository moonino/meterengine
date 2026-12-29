#!/usr/bin/env bash
# 상시 부하를 거는 동안 새 판을 올리고 전환 단계를 0, 1, 0으로 바꾼다. 실패한 요청과 두 저장소의 건수를 낸다.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <실행 이름> <부하 전에 띄워 둘 옛 판의 태그>" >&2
  exit 1
fi
RUN_ID="$1"
OLD_IMAGE_TAG="$2"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
LOAD_SECONDS=330
# 교체 전의 평상시 구간을 결과에 남기려고 부하를 먼저 걸고 기다린다.
SECONDS_BEFORE_ROLLOUT=20
SECONDS_IN_STAGE_ZERO=60
SECONDS_IN_DUAL_WRITE=90
ROLLOUT_TIMEOUT=180s
# 단계를 바꾼 직후와 직전에 받은 이벤트는 어느 단계에서 저장됐는지 알 수 없다. 서버가 단계를 다시 읽는 간격(5초)의 두 배를 뺀다.
BOUNDARY_SECONDS=10

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$(dirname "$0")/stores.sh"
source "$REPOSITORY/deploy/kubernetes/scripts/argocd-sync.sh"
# 재는 동안 helm으로 바꾼 값을 Argo CD가 되돌리지 않게 한다. 끝나면 다시 켜서 Git의 내용으로 돌아간다.
pause_automatic_sync
trap resume_automatic_sync EXIT

wait_for_rollout() {
  for role in api ingest consumer; do
    kubectl -n "$NAMESPACE" rollout status "deployment/$role" --timeout="$ROLLOUT_TIMEOUT" >/dev/null
  done
}

count_between() {
  local window="received_at >= '$1'::timestamptz + interval '$BOUNDARY_SECONDS seconds' AND received_at < '$2'::timestamptz - interval '$BOUNDARY_SECONDS seconds'"
  echo "PostgreSQL $(postgres "SELECT count(*) FROM event WHERE $window")"
  local from="parseDateTime64BestEffort('$1', 6, 'UTC') + INTERVAL $BOUNDARY_SECONDS SECOND"
  local to="parseDateTime64BestEffort('$2', 6, 'UTC') - INTERVAL $BOUNDARY_SECONDS SECOND"
  echo "ClickHouse $(clickhouse "SELECT count() FROM event WHERE received_at >= $from AND received_at < $to")"
}

# 옛 판을 단계 0으로 띄워 둔다. 단계 표는 새 판이 처음 뜰 때 생기므로 첫 실행에는 없을 수 있다.
helm upgrade meterengine "$REPOSITORY/deploy/kubernetes/chart" -n "$NAMESPACE" --set image.tag="$OLD_IMAGE_TAG" >/dev/null
wait_for_rollout
if [ "$(postgres "SELECT to_regclass('event_store_transition') IS NOT NULL")" = "t" ]; then
  change_stage 0 >/dev/null
fi
clickhouse_rows_before=$(clickhouse 'SELECT count() FROM event')

BASE_URL="${BASE_URL:-http://localhost:28080}" \
  "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2>/dev/null &
load=$!

sleep "$SECONDS_BEFORE_ROLLOUT"
rollout_started=$(date +%s)
# 값을 주지 않으면 helm이 앞에서 준 옛 판의 태그를 그대로 다시 쓴다. 차트에 적힌 값으로 되돌린다.
helm upgrade meterengine "$REPOSITORY/deploy/kubernetes/chart" -n "$NAMESPACE" --reset-values >/dev/null
wait_for_rollout || echo "교체가 $ROLLOUT_TIMEOUT 안에 끝나지 않았다" >&2
echo "새 판으로 교체 $(( $(date +%s) - rollout_started ))초 (부하 시작 뒤 ${SECONDS_BEFORE_ROLLOUT}초에 시작)"
# 내려가는 옛 판의 파드에는 단계 지표가 없다. 새 판의 파드만 남을 때까지 기다린다.
wait_until_every_pod_reads 0

delay_at_start=$(consumer_storage_delay)
sleep "$SECONDS_IN_STAGE_ZERO"
delay_before_dual_write=$(consumer_storage_delay)
echo "단계 0 동안 ClickHouse에 늘어난 행 $(( $(clickhouse 'SELECT count() FROM event') - clickhouse_rows_before ))"

turned_on_at=$(change_stage 1)
turned_on=$(date +%s)
wait_until_every_pod_reads 1
echo "단계 1로 바꾼 뒤 모든 파드가 읽기까지 $(( $(date +%s) - turned_on ))초"
sleep "$SECONDS_IN_DUAL_WRITE"
delay_after_dual_write=$(consumer_storage_delay)

turned_off_at=$(change_stage 0)
turned_off=$(date +%s)
wait_until_every_pod_reads 0
echo "단계 0으로 되돌린 뒤 모든 파드가 읽기까지 $(( $(date +%s) - turned_off ))초"

wait "$load"
wait_until_stored
delay_at_end=$(consumer_storage_delay)

echo "이중 쓰기를 켠 시각 $turned_on_at, 끈 시각 $turned_off_at"
echo "켠 동안 받은 이벤트(앞뒤 ${BOUNDARY_SECONDS}초 제외):"
count_between "$turned_on_at" "$turned_off_at"
echo "이번 실행에서 ClickHouse에 늘어난 행 $(( $(clickhouse 'SELECT count() FROM event') - clickhouse_rows_before ))"
echo "ClickHouse의 행 수와 서로 다른 이벤트 수 $(clickhouse 'SELECT count(), uniqExact(organization_id, environment_scope_id, transaction_id) FROM event' | tr '\t' ' ')"
echo "받은 시각부터 저장까지의 평균: 단계 0 $(mean_delay_between "$delay_at_start" "$delay_before_dual_write"), 단계 1 $(mean_delay_between "$delay_before_dual_write" "$delay_after_dual_write"), 다시 단계 0 $(mean_delay_between "$delay_after_dual_write" "$delay_at_end")"

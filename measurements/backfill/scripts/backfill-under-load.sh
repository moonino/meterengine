#!/usr/bin/env bash
# 이중 쓰기를 켜고 상시 부하를 건 채 Job으로 이미 쌓인 이벤트를 옮긴다. 걸린 시간, 실패한 요청, 두 저장소의 건수를 낸다.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <실행 이름> <부하를 보낼 시간(초)>" >&2
  exit 1
fi
RUN_ID="$1"
LOAD_SECONDS="$2"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
CHART="$REPOSITORY/deploy/kubernetes/chart"
DUAL_WRITE_SCRIPTS="$REPOSITORY/measurements/dual-write/scripts"
JOB=job/event-backfill
DUAL_WRITE=1
# 옮기는 작업은 단계를 바꾼 뒤 30초가 지나야 시작한다. 그보다 조금 더 기다린다.
SETTLING_SECONDS=35
PROGRESS_INTERVAL_SECONDS=15
# 범위를 주지 않고 표 전체를 견줄 때 쓰는 시작이다. 어느 이벤트보다 앞이다.
BEFORE_EVERY_EVENT=2000-01-01T00:00:00Z

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$DUAL_WRITE_SCRIPTS/stores.sh"
source "$REPOSITORY/deploy/kubernetes/scripts/argocd-sync.sh"
# 재는 동안 helm으로 바꾼 값을 Argo CD가 되돌리지 않게 한다. 끝나면 다시 켜서 Git의 내용으로 돌아간다.
pause_automatic_sync
DEPLOYED_IMAGE_VALUES="$(deployed_image_values)"

work=$(mktemp -d)
trap 'rm -rf "$work"; resume_automatic_sync' EXIT

turn_dual_write_on() {
  if [ "$(postgres 'SELECT stage FROM event_store_transition')" != "$DUAL_WRITE" ]; then
    change_stage "$DUAL_WRITE" >/dev/null
  fi
  wait_until_every_pod_reads "$DUAL_WRITE"
}

create_backfill_job() {
  helm upgrade meterengine "$CHART" -n "$NAMESPACE" --reset-values --set-string "$DEPLOYED_IMAGE_VALUES" --set backfill.enabled=true >/dev/null
}

remove_backfill_job() {
  helm upgrade meterengine "$CHART" -n "$NAMESPACE" --reset-values --set-string "$DEPLOYED_IMAGE_VALUES" >/dev/null
}

job_conditions() {
  kubectl -n "$NAMESPACE" get "$JOB" -o jsonpath='{range .status.conditions[?(@.status=="True")]}{.type}{" "}{end}'
}

job_has() {
  case " $(job_conditions) " in *" $1 "*) return 0 ;; *) return 1 ;; esac
}

progress() {
  postgres "SELECT '읽은 ' || read_count || ', 넣은 ' || inserted_count FROM event_backfill"
}

wait_until_job_ends() {
  local started_at_seconds="$1"
  until job_has Complete || job_has Failed; do
    sleep "$PROGRESS_INTERVAL_SECONDS"
    echo "  $(($(date +%s) - started_at_seconds))초: $(progress)"
  done
}

clickhouse_rows() {
  clickhouse "SELECT count() FROM event"
}

clickhouse_keys() {
  clickhouse "SELECT uniqExact(organization_id, environment_scope_id, transaction_id) FROM event"
}

echo "옮기기 전: PostgreSQL $(postgres 'SELECT count(*) FROM event'), ClickHouse $(clickhouse_rows)"
turn_dual_write_on
BASE_URL="${BASE_URL:-http://localhost:28080}" \
  "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" >"$work/load.txt" 2>/dev/null &
load=$!
sleep "$SETTLING_SECONDS"

delay_before=$(consumer_storage_delay)
started_at_seconds=$(date +%s)
create_backfill_job
wait_until_job_ends "$started_at_seconds"
elapsed_seconds=$(($(date +%s) - started_at_seconds))
delay_after=$(consumer_storage_delay)

if job_has Failed; then
  echo "Job이 실패로 끝났다. 지우지 않고 둔다: kubectl -n $NAMESPACE logs $JOB" >&2
  exit 1
fi
if kill -0 "$load" 2>/dev/null; then
  echo "옮기기가 부하가 흐르는 동안 끝났다"
else
  echo "부하가 옮기기보다 먼저 끝났다. 부하 시간을 늘려 다시 재야 한다"
fi
echo "Job을 만든 뒤 끝날 때까지 ${elapsed_seconds}초(파드가 뜨는 시간 포함), 띄운 파드 $(kubectl -n "$NAMESPACE" get pods -l job-name=event-backfill --no-headers | wc -l | tr -d ' ')"
echo "진행 기록: $(postgres "SELECT '읽은 ' || read_count || ', 넣은 ' || inserted_count || ', 옮긴 시간 ' || round(extract(epoch FROM finished_at - started_at)) || '초, 받은 시각의 끝 ' || received_end_at FROM event_backfill")"
echo "옮기는 동안 받은 뒤 저장까지의 평균 $(mean_delay_between "$delay_before" "$delay_after")"

wait "$load"
cat "$work/load.txt"
wait_until_stored
remove_backfill_job

rows=$(clickhouse_rows)
keys=$(clickhouse_keys)
echo "옮긴 뒤: PostgreSQL $(postgres 'SELECT count(*) FROM event'), ClickHouse 행 $rows, 키 $keys, 겹쳐 들어간 행 $((rows - keys))"
"$DUAL_WRITE_SCRIPTS/compare-stores.sh" "$BEFORE_EVERY_EVENT" "$(postgres "SELECT to_char(now() AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"')")"
echo "단계는 1에 둔다. 0으로 돌리면 그 사이에 받은 이벤트가 ClickHouse에 없다"

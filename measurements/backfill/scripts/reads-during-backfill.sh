#!/usr/bin/env bash
# ClickHouse의 이벤트를 비우고 정한 속도로 다시 옮기면서 조회 시간을 잰다. 재고 나면 Job을 지운다(옮기기는 끝나지 않은 채로 남는다).
set -euo pipefail

if [ "$#" -ne 3 ]; then
  echo "사용법: $0 <실행 이름> <묶음 크기> <묶음 사이에 쉬는 시간>" >&2
  echo "예: $0 speed-default-1 1000 100ms" >&2
  exit 1
fi
RUN_ID="$1"
BATCH_SIZE="$2"
PAUSE="$3"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
CHART="$REPOSITORY/deploy/kubernetes/chart"
JOB_PODS="job-name=event-backfill"
DUAL_WRITE=1
POD_TIMEOUT=180s
START_TIMEOUT_SECONDS=120
# 사용량 조회 한 번이 4초를 넘는다. 옮기기가 끝나기 전에 다 재도록 횟수를 적게 둔다.
READ_REPEATS=6

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"
source "$REPOSITORY/deploy/kubernetes/scripts/argocd-sync.sh"
# 재는 동안 helm으로 바꾼 값을 Argo CD가 되돌리지 않게 한다. 끝나면 다시 켜서 Git의 내용으로 돌아간다.
pause_automatic_sync
DEPLOYED_IMAGE_VALUES="$(deployed_image_values)"
trap resume_automatic_sync EXIT

remove_backfill_job() {
  helm upgrade meterengine "$CHART" -n "$NAMESPACE" --reset-values --set-string "$DEPLOYED_IMAGE_VALUES" >/dev/null
  kubectl -n "$NAMESPACE" wait --for=delete pod -l "$JOB_PODS" --timeout="$POD_TIMEOUT" >/dev/null
}

create_backfill_job() {
  helm upgrade meterengine "$CHART" -n "$NAMESPACE" --reset-values --set-string "$DEPLOYED_IMAGE_VALUES" \
    --set backfill.enabled=true --set backfill.batchSize="$BATCH_SIZE" --set backfill.pause="$PAUSE" >/dev/null
}

# 단계 1에서 ClickHouse에 든 것은 모두 PostgreSQL에 있다. 비워도 옮기는 작업이 다시 채운다.
empty_destination() {
  postgres "DELETE FROM event_backfill" >/dev/null
  clickhouse "TRUNCATE TABLE event"
}

read_count() {
  postgres "SELECT COALESCE((SELECT read_count FROM event_backfill), 0)"
}

wait_until_moving() {
  local waited=0
  until [ "$(read_count)" -gt 0 ]; do
    if [ "$waited" -ge "$START_TIMEOUT_SECONDS" ]; then
      echo "${START_TIMEOUT_SECONDS}초가 지나도 옮기기가 시작되지 않았다" >&2
      exit 1
    fi
    sleep 1
    waited=$((waited + 1))
  done
}

still_moving() {
  [ "$(postgres 'SELECT count(*) FROM event_backfill WHERE finished_at IS NULL')" = 1 ]
}

if [ "$(postgres 'SELECT stage FROM event_store_transition')" != "$DUAL_WRITE" ]; then
  echo "이중 쓰기(단계 1)가 켜져 있어야 한다" >&2
  exit 1
fi

remove_backfill_job
empty_destination
create_backfill_job
wait_until_moving

read_before=$(read_count)
started_at_seconds=$(date +%s)
TARGET="$REPOSITORY/measurements/cluster-baseline/target.sh" READS=usage,events_page REPEATS="$READ_REPEATS" \
  "$REPOSITORY/measurements/local-baseline/scripts/measure-reads.sh" "$RUN_ID"
elapsed_seconds=$(($(date +%s) - started_at_seconds))
read_after=$(read_count)

if still_moving; then
  echo "재는 동안 옮긴 속도: 초당 $(((read_after - read_before) / elapsed_seconds))건(${elapsed_seconds}초에 $((read_after - read_before))건)"
else
  echo "재는 도중에 옮기기가 끝났다. 이 값은 쓰지 않는다"
fi
echo "PostgreSQL 파드의 CPU와 메모리: $(kubectl -n "$NAMESPACE" top pod postgres-0 --no-headers | awk '{print $2, $3}')"
remove_backfill_job

#!/usr/bin/env bash
# 복사본에서 Job으로 이벤트를 옮기면서 본 저장소를 읽는 조회의 시간을 잰다. 본 저장소는 읽기만 한다.
set -euo pipefail

if [ "$#" -ne 3 ]; then
  echo "사용법: $0 <실행 이름> <묶음 크기> <묶음 사이에 쉬는 시간>" >&2
  echo "예: $0 copy-default 1000 100ms" >&2
  exit 1
fi
RUN_ID="$1"
BATCH_SIZE="$2"
PAUSE="$3"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
CHART="$REPOSITORY/deploy/kubernetes/chart"
DUAL_WRITE_SCRIPTS="$REPOSITORY/measurements/dual-write/scripts"
# 차트의 Job과 이름이 달라 릴리스가 관리하는 Job과 섞이지 않는다.
JOB_NAME=event-backfill-copy
JOB="job/$JOB_NAME"
DUAL_WRITE=1
READ_REPEATS=6
BEFORE_EVERY_EVENT=2000-01-01T00:00:00Z

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$DUAL_WRITE_SCRIPTS/stores.sh"
source "$(dirname "$0")/copy.sh"

require_copy() {
  if ! copy_exists; then
    echo "복사본이 없다. prepare-copy.sh로 먼저 만든다" >&2
    exit 1
  fi
  if [ "$(copy_postgres 'SELECT stage FROM event_store_transition')" != "$DUAL_WRITE" ]; then
    echo "복사본의 단계가 1이 아니다. 옮기는 작업이 시작하지 않는다" >&2
    exit 1
  fi
}

# 앞선 실행이 남긴 것을 지워 처음부터 옮긴다.
empty_copy_destination() {
  kubectl -n "$NAMESPACE" delete "$JOB" --ignore-not-found --wait >/dev/null
  copy_postgres 'DELETE FROM event_backfill' >/dev/null
  copy_clickhouse 'TRUNCATE TABLE event'
}

# 차트의 Job 정의를 그대로 쓰고 두 저장소의 자리만 복사본으로 바꾼다.
create_copy_job() {
  helm template meterengine "$CHART" -n "$NAMESPACE" --show-only templates/backfill-job.yaml \
    --set backfill.enabled=true --set backfill.batchSize="$BATCH_SIZE" --set backfill.pause="$PAUSE" \
    --set database.url="$COPY_POSTGRES_URL" --set clickhouse.database="$COPY_CLICKHOUSE_DATABASE" \
    | sed "s/^  name: event-backfill$/  name: $JOB_NAME/" \
    | kubectl -n "$NAMESPACE" apply -f - >/dev/null
}

job_conditions() {
  kubectl -n "$NAMESPACE" get "$JOB" -o jsonpath='{range .status.conditions[?(@.status=="True")]}{.type}{" "}{end}'
}

job_has() {
  case " $(job_conditions) " in *" $1 "*) return 0 ;; *) return 1 ;; esac
}

progress() {
  copy_postgres "SELECT '읽은 ' || read_count || ', 넣은 ' || inserted_count FROM event_backfill"
}

# 본 저장소의 사용량 조회와 이벤트 목록 조회를 한 번에 하나씩 보낸다.
measure_reads() {
  TARGET="$REPOSITORY/measurements/cluster-baseline/target.sh" READS=usage,events_page REPEATS="$READ_REPEATS" \
    "$REPOSITORY/measurements/local-baseline/scripts/measure-reads.sh" "$1" | sed 's/^/    /'
}

measure_reads_until_job_ends() {
  local started_at_seconds="$1" round=1
  until job_has Complete || job_has Failed; do
    echo "  $(($(date +%s) - started_at_seconds))초: $(progress)"
    measure_reads "$RUN_ID-during-$round"
    round=$((round + 1))
  done
}

require_copy
empty_copy_destination
echo "옮기기 전: PostgreSQL 복사본 $(copy_postgres 'SELECT count(*) FROM event'), ClickHouse 복사본 $(copy_clickhouse 'SELECT count() FROM event')"
echo "  옮기기 전의 조회"
measure_reads "$RUN_ID-before"

started_at_seconds=$(date +%s)
create_copy_job
measure_reads_until_job_ends "$started_at_seconds"
if job_has Failed; then
  echo "Job이 실패로 끝났다. 지우지 않고 둔다: kubectl -n $NAMESPACE logs $JOB" >&2
  exit 1
fi

echo "Job을 만든 뒤 끝날 때까지 $(($(date +%s) - started_at_seconds))초(파드가 뜨는 시간과 마지막 조회 측정 포함), 띄운 파드 $(kubectl -n "$NAMESPACE" get pods -l "job-name=$JOB_NAME" --no-headers | wc -l | tr -d ' ')"
echo "진행 기록: $(copy_postgres "SELECT '읽은 ' || read_count || ', 넣은 ' || inserted_count || ', 옮긴 시간 ' || round(extract(epoch FROM finished_at - started_at)) || '초' FROM event_backfill")"
echo "PostgreSQL 파드의 CPU와 메모리: $(kubectl -n "$NAMESPACE" top pod postgres-0 --no-headers | awk '{print $2, $3}')"
kubectl -n "$NAMESPACE" delete "$JOB" --wait >/dev/null

rows=$(copy_clickhouse 'SELECT count() FROM event')
keys=$(copy_clickhouse 'SELECT uniqExact(organization_id, environment_scope_id, transaction_id) FROM event')
echo "옮긴 뒤: PostgreSQL 복사본 $(copy_postgres 'SELECT count(*) FROM event'), ClickHouse 복사본 행 $rows, 키 $keys, 겹쳐 들어간 행 $((rows - keys))"
echo "ClickHouse 복사본의 조각과 크기: $(copy_clickhouse "SELECT count(), formatReadableSize(sum(bytes_on_disk)) FROM system.parts WHERE database = '$COPY_CLICKHOUSE_DATABASE' AND table = 'event' AND active" | tr '\t' ' ')"
POSTGRES_DATABASE="$COPY_POSTGRES_DATABASE" CLICKHOUSE_DATABASE="$COPY_CLICKHOUSE_DATABASE" \
  "$DUAL_WRITE_SCRIPTS/compare-stores.sh" "$BEFORE_EVERY_EVENT" "$(postgres "SELECT to_char(now() AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"')")"

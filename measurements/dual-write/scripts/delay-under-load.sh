#!/usr/bin/env bash
# 이중 쓰기를 켠 채 상시 부하를 걸고, 받은 뒤 저장까지의 평균과 ClickHouse 삽입에 든 시간을 낸다.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "사용법: $0 <실행 이름>" >&2
  exit 1
fi
RUN_ID="$1"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
LOAD_SECONDS=70
INSERT_SETTINGS="'async_insert', 'wait_for_async_insert', 'async_insert_busy_timeout_min_ms', 'async_insert_busy_timeout_max_ms'"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$(dirname "$0")/stores.sh"

# 설정은 계정의 프로필에 걸린다. 앱이 쓰는 계정으로 물어야 앱이 받는 값이 나온다.
clickhouse_as_application() {
  local password
  password=$(kubectl -n "$NAMESPACE" get secret clickhouse -o jsonpath='{.data.password}' | base64 -d)
  kubectl -n "$NAMESPACE" exec "$CLICKHOUSE_POD" -c clickhouse -- \
    clickhouse-client --user meterengine --password "$password" -q "$1"
}

echo "삽입 설정: $(clickhouse_as_application "SELECT name, value FROM system.settings WHERE name IN ($INSERT_SETTINGS) ORDER BY name FORMAT TSV" | tr '\t\n' '= ')"

change_stage 1 >/dev/null
wait_until_every_pod_reads 1
started_at=$(clickhouse "SELECT now64(6, 'UTC')")
delay_before=$(consumer_storage_delay)

BASE_URL="${BASE_URL:-http://localhost:28080}" \
  "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2>/dev/null
wait_until_stored
delay_after=$(consumer_storage_delay)

change_stage 0 >/dev/null
wait_until_every_pod_reads 0

since="toDateTime64('$started_at', 6, 'UTC')"
clickhouse "SYSTEM FLUSH LOGS"
echo "받은 뒤 저장까지의 평균 $(mean_delay_between "$delay_before" "$delay_after")"
echo "ClickHouse 삽입(횟수, 평균 ms, p95 ms, 한 번에 평균 몇 건): $(clickhouse "SELECT count(), round(avg(query_duration_ms), 1), round(quantile(0.95)(query_duration_ms), 1), round(avg(written_rows), 1) FROM system.query_log WHERE type = 'QueryFinish' AND user = 'meterengine' AND query_kind = 'Insert' AND event_time_microseconds >= $since" | tr '\t' ' ')"
echo "그동안 새로 생긴 파트와 병합 횟수 $(clickhouse "SELECT countIf(event_type = 'NewPart'), countIf(event_type = 'MergeParts') FROM system.part_log WHERE table = 'event' AND event_time_microseconds >= $since" | tr '\t' ' '), 지금 활성 파트 $(clickhouse "SELECT count() FROM system.parts WHERE table = 'event' AND active")"
echo "이 실행의 이벤트: PostgreSQL $(postgres "SELECT count(*) FROM event WHERE transaction_id LIKE '$RUN_ID-%'"), ClickHouse $(clickhouse "SELECT count() FROM event WHERE startsWith(transaction_id, '$RUN_ID-')")"

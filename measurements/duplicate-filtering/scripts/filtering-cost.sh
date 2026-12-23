#!/usr/bin/env bash
# 버릴 수 있는 복사 표에 같은 이벤트를 겹쳐 넣고, 중복을 거르는 조회 방법마다 답이 맞는지와 걸린 시간을 낸다.
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
PROBE_TABLE=event_duplicate_probe
RUNS_PER_QUERY=7
EVENT_KEY="organization_id, environment_scope_id, transaction_id"
EVENT_COLUMNS="$EVENT_KEY, customer_id, type, properties, occurred_at, received_at, environment_id, request_id, actor_type, actor_id"
# 한 고객사의 한 달 사용량(입력 토큰의 합)을 고객마다 낸다. 사용량 조회가 하는 일의 가장 단순한 꼴이다.
EVENT_TYPE=llm_request
SUMMED_PROPERTY=input_tokens
MONTH_START_UTC='2026-11-30 15:00:00'
MONTH_END_UTC='2026-12-31 15:00:00'
# 겹쳐 넣을 이벤트를 고르는 몫이다. 10으로 나눈 나머지가 0인 것(10%)을 먼저, 나머지를 그 다음에 넣는다.
DUPLICATE_BUCKETS=10

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

run_tag="duplicate-filtering-$(date +%Y%m%d%H%M%S)"
organization=$(postgres "SELECT DISTINCT organization_id FROM event LIMIT 1")
environment_scope=$(postgres "SELECT DISTINCT environment_scope_id FROM event LIMIT 1")
scope="organization_id = '$organization' AND environment_scope_id = '$environment_scope' AND type = '$EVENT_TYPE' AND occurred_at >= toDateTime64('$MONTH_START_UTC', 6, 'UTC') AND occurred_at < toDateTime64('$MONTH_END_UTC', 6, 'UTC')"
value="JSONExtractInt(properties, '$SUMMED_PROPERTY')"

usage_query() {
  case "$1" in
    거르지않음) echo "SELECT customer_id, sum($value) FROM $PROBE_TABLE WHERE $scope GROUP BY customer_id" ;;
    FINAL) echo "SELECT customer_id, sum($value) FROM $PROBE_TABLE FINAL WHERE $scope GROUP BY customer_id" ;;
    LIMIT_BY) echo "SELECT customer_id, sum(value) FROM (SELECT customer_id, $value AS value FROM $PROBE_TABLE WHERE $scope LIMIT 1 BY $EVENT_KEY) GROUP BY customer_id" ;;
    GROUP_BY) echo "SELECT customer_id, sum(value) FROM (SELECT any(customer_id) AS customer_id, any($value) AS value FROM $PROBE_TABLE WHERE $scope GROUP BY $EVENT_KEY) GROUP BY customer_id" ;;
  esac
}

# 두 저장소가 UUID를 다른 차례로 정렬한다. 꺼낸 줄을 같은 규칙으로 정렬한 뒤 견준다.
fingerprint() {
  LC_ALL=C sort | md5
}

postgres_answer() {
  postgres "SELECT customer_id, sum((properties ->> '$SUMMED_PROPERTY')::bigint) FROM event
            WHERE organization_id = '$organization' AND environment_scope_id = '$environment_scope' AND type = '$EVENT_TYPE'
              AND occurred_at >= '$MONTH_START_UTC+00' AND occurred_at < '$MONTH_END_UTC+00'
            GROUP BY customer_id" | tr '|' '\t' | fingerprint
}

verdict() {
  if [ "$(clickhouse "$1 FORMAT TSV" | fingerprint)" = "$expected_answer" ]; then echo "맞음"; else echo "틀림"; fi
}

time_and_memory() {
  local comment="$run_tag-$1-$2" query
  query=$(usage_query "$2")
  for _ in $(seq "$RUNS_PER_QUERY"); do
    clickhouse "$query FORMAT Null SETTINGS log_comment = '$comment'"
  done
  clickhouse "SYSTEM FLUSH LOGS"
  clickhouse "SELECT concat('중앙값 ', toString(quantileExact(0.5)(query_duration_ms)), 'ms, 최소 ', toString(min(query_duration_ms)), 'ms, 메모리 ', toString(round(max(memory_usage) / 1048576)), 'MiB')
              FROM system.query_log WHERE type = 'QueryFinish' AND log_comment = '$comment'"
}

measure() {
  local method
  echo "== $1: 행 $(clickhouse "SELECT count() FROM $PROBE_TABLE"), 서로 다른 이벤트 $(clickhouse "SELECT uniqExact($EVENT_KEY) FROM $PROBE_TABLE"), 활성 파트 $(clickhouse "SELECT count() FROM system.parts WHERE table = '$PROBE_TABLE' AND active")"
  for method in 거르지않음 FINAL LIMIT_BY GROUP_BY; do
    echo "$method: 답 $(verdict "$(usage_query "$method")"), $(time_and_memory "$1" "$method")"
  done
}

copy_events_from_postgres() {
  local password
  password=$(kubectl -n "$NAMESPACE" get secret postgres -o jsonpath='{.data.password}' | base64 -d)
  clickhouse "DROP TABLE IF EXISTS $PROBE_TABLE"
  clickhouse "CREATE TABLE $PROBE_TABLE AS event"
  clickhouse "INSERT INTO $PROBE_TABLE ($EVENT_COLUMNS) SELECT $EVENT_COLUMNS FROM postgresql('postgres:5432', 'meterengine', 'event', 'meterengine', '$password')"
  clickhouse "OPTIMIZE TABLE $PROBE_TABLE FINAL"
}

# 병합이 돌면 겹친 줄이 재는 도중에 사라진다. 재는 동안은 이 표의 병합을 멈춘다.
insert_duplicates_where() {
  clickhouse "INSERT INTO $PROBE_TABLE SELECT * FROM (SELECT * FROM $PROBE_TABLE WHERE cityHash64(transaction_id) % $DUPLICATE_BUCKETS $1)"
}

expected_answer=$(postgres_answer)
copy_events_from_postgres
clickhouse "SYSTEM STOP MERGES $PROBE_TABLE"
measure "중복 없음"
insert_duplicates_where "= 0"
measure "10%가 두 번"
insert_duplicates_where "!= 0 LIMIT 1 BY $EVENT_KEY"
measure "모두 두 번"
clickhouse "SYSTEM START MERGES $PROBE_TABLE"
clickhouse "OPTIMIZE TABLE $PROBE_TABLE FINAL"
measure "합친 뒤"
clickhouse "DROP TABLE $PROBE_TABLE"

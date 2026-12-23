#!/usr/bin/env bash
# 이벤트 표의 정렬 키 후보마다 사용량 조회와 이미 있는 이벤트를 찾는 조회의 시간, 읽은 행, 표 크기를 낸다.
# 사용법: sort-key-cost.sh <배수>   이벤트를 몇 배로 불려 잴지 정한다(1이면 그대로).
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
COPIES="${1:?이벤트를 몇 배로 불릴지 적는다(예: 1, 8)}"
PROBE_DATABASE=sort_key_probe
RUNS_PER_QUERY=7
SUMMED_PROPERTY=input_tokens
DIMENSION_PROPERTY=model
COMMON_TYPE=llm_request
RARE_TYPE=network_traffic
RARE_TYPE_PROPERTY=egress_gb
MONTH_START_UTC='2026-11-30 15:00:00'
MONTH_END_UTC='2026-12-31 15:00:00'
# 컨슈머가 한 번에 받는 묶음의 상한이다. 이 수만큼의 키를 한 번에 찾는다.
LOOKUP_KEYS=500
# 표에서 찾을 키를 고르게 뽑으려고 해시의 나머지로 거른다.
LOOKUP_SAMPLING_DIVISOR=997
# 키 500개를 한 번에 찾으면 키마다의 오탐이 쌓인다. 0.01이면 거의 모든 그래뉼이 걸려 건너뛰지 못했다(160개 가운데 158개).
BLOOM_FALSE_POSITIVE_RATE=0.00001
# ClickHouse는 남은 메모리가 스레드당 1GiB에 못 미치면 조회 스레드를 줄인다. 3Gi 파드에서는 몇 MiB 차이로 2개와 1개를 오가서 잴 때는 끈다.
STEADY_THREADS="max_threads_min_free_memory_per_thread = 0"
BY_TRANSACTION="organization_id, environment_scope_id, transaction_id"
BY_USAGE="organization_id, environment_scope_id, type, customer_id, occurred_at, transaction_id"
TABLES="by_transaction by_usage by_usage_indexed"
QUERIES="한달사용량 한고객사용량 드문종류사용량 있는키찾기 없는키찾기"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

run_tag="sort-key-$(date +%Y%m%d%H%M%S)"
organization=$(postgres "SELECT DISTINCT organization_id FROM event LIMIT 1")
environment_scope=$(postgres "SELECT DISTINCT environment_scope_id FROM event LIMIT 1")
scope="organization_id = '$organization' AND environment_scope_id = '$environment_scope'"
month="occurred_at >= toDateTime64('$MONTH_START_UTC', 6, 'UTC') AND occurred_at < toDateTime64('$MONTH_END_UTC', 6, 'UTC')"

sort_key_of() {
  case "$1" in
    by_transaction) echo "$BY_TRANSACTION" ;;
    by_usage | by_usage_indexed) echo "$BY_USAGE" ;;
  esac
}

# 정렬 키의 앞이 transaction_id가 아니면 번호로 찾을 때 표를 다 읽는다. 블룸 필터 인덱스로 건너뛸 수 있는지 본다.
extra_index_of() {
  case "$1" in
    by_usage_indexed) echo ", INDEX transaction_id_filter transaction_id TYPE bloom_filter($BLOOM_FALSE_POSITIVE_RATE) GRANULARITY 1" ;;
    *) echo "" ;;
  esac
}

create_probe_table() {
  clickhouse "CREATE TABLE $PROBE_DATABASE.$1
              (organization_id UUID, environment_scope_id UUID, transaction_id String, customer_id UUID,
               type LowCardinality(String), properties String,
               occurred_at DateTime64(6, 'UTC'), received_at DateTime64(6, 'UTC')$(extra_index_of "$1"))
              ENGINE = ReplacingMergeTree PARTITION BY toYYYYMM(occurred_at) ORDER BY ($(sort_key_of "$1"))"
}

# 실제 표처럼 여러 번에 나눠 넣어 파트가 여럿인 채로 잰다. 첫 벌은 번호 그대로, 나머지는 번호 뒤에 벌 번호를 붙인다.
fill_probe_table() {
  local copy
  for copy in $(seq 0 $((COPIES - 1))); do
    clickhouse "INSERT INTO $PROBE_DATABASE.$1
                SELECT organization_id, environment_scope_id,
                       if($copy = 0, transaction_id, concat(transaction_id, '-copy-', toString($copy))),
                       customer_id, type, properties, occurred_at, received_at
                FROM event FINAL"
  done
}

usage_rows() {
  echo "SELECT customer_id, JSONExtractRaw(properties, '$DIMENSION_PROPERTY') AS dimension, toDecimal256(JSONExtractRaw(properties, '$3'), 30) AS value
        FROM $PROBE_DATABASE.$1 FINAL WHERE $scope AND type = '$2' AND $month$4"
}

lookup() {
  echo "SELECT DISTINCT organization_id, environment_scope_id, transaction_id FROM $PROBE_DATABASE.$1
        WHERE (organization_id, environment_scope_id, transaction_id) IN (SELECT toUUID('$organization'), toUUID('$environment_scope'), arrayJoin($2))"
}

query_of() {
  local grouping="GROUP BY GROUPING SETS ((customer_id, dimension), (customer_id))"
  case "$2" in
    한달사용량) echo "SELECT customer_id, dimension, sum(value) FROM ($(usage_rows "$1" "$COMMON_TYPE" "$SUMMED_PROPERTY" "")) $grouping" ;;
    한고객사용량) echo "SELECT customer_id, dimension, sum(value) FROM ($(usage_rows "$1" "$COMMON_TYPE" "$SUMMED_PROPERTY" " AND customer_id = '$one_customer'")) $grouping" ;;
    드문종류사용량) echo "SELECT customer_id, dimension, sum(value) FROM ($(usage_rows "$1" "$RARE_TYPE" "$RARE_TYPE_PROPERTY" "")) $grouping" ;;
    있는키찾기) lookup "$1" "$stored_keys" ;;
    없는키찾기) lookup "$1" "$absent_keys" ;;
  esac
}

answer_of() {
  clickhouse "SELECT count(), sum(cityHash64(*)) FROM ($(query_of "$1" "$2"))" | tr '\t' ' '
}

measure() {
  local comment="$run_tag-$1-$2"
  for _ in $(seq "$RUNS_PER_QUERY"); do
    clickhouse "$(query_of "$1" "$2") FORMAT Null SETTINGS log_comment = '$comment', $STEADY_THREADS"
  done
  clickhouse "SYSTEM FLUSH LOGS"
  clickhouse "SELECT concat('중앙값 ', toString(quantileExact(0.5)(query_duration_ms)), 'ms, 최소 ', toString(min(query_duration_ms)), 'ms, 읽은 행 ', toString(any(read_rows)), ', 메모리 ', toString(round(max(memory_usage) / 1048576)), 'MiB')
              FROM system.query_log WHERE type = 'QueryFinish' AND log_comment = '$comment'"
}

size_of() {
  clickhouse "SELECT concat('행 ', toString(sum(rows)), ', 파트 ', toString(count()), ', 크기 ', formatReadableSize(sum(bytes_on_disk)), ', 그 가운데 건너뛰기 인덱스 ', formatReadableSize(sum(secondary_indices_compressed_bytes)))
              FROM system.parts WHERE active AND database = '$PROBE_DATABASE' AND table = '$1'"
}

clickhouse "DROP DATABASE IF EXISTS $PROBE_DATABASE"
clickhouse "CREATE DATABASE $PROBE_DATABASE"
trap 'clickhouse "DROP DATABASE IF EXISTS $PROBE_DATABASE"' EXIT
for table in $TABLES; do
  create_probe_table "$table"
  fill_probe_table "$table"
done

one_customer=$(clickhouse "SELECT customer_id FROM event WHERE type = '$COMMON_TYPE' LIMIT 1")
# 번호 순으로 뽑으면 이웃한 번호만 모여 번호 순 정렬 키에 유리해진다. 해시 순으로 뽑아 표 전체에 흩어지게 한다.
stored_keys=$(clickhouse "SELECT groupArray(transaction_id) FROM (SELECT transaction_id FROM $PROBE_DATABASE.by_transaction WHERE cityHash64(transaction_id) % $LOOKUP_SAMPLING_DIVISOR = 0 ORDER BY cityHash64(transaction_id) LIMIT $LOOKUP_KEYS)")
absent_keys="arrayMap(number -> concat('absent-', toString(number)), range($LOOKUP_KEYS))"

echo "배수 $COPIES"
for table in $TABLES; do
  echo "== $table: $(size_of "$table")"
  for query in $QUERIES; do
    echo "$query: 답 $(answer_of "$table" "$query"), $(measure "$table" "$query")"
  done
done

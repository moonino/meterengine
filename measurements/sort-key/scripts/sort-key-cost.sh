#!/usr/bin/env bash
# 이벤트 표의 정렬 키 후보마다 사용량 조회와 이미 있는 이벤트를 찾는 조회의 시간, 읽은 행, 표 크기를 낸다.
# 사용법: sort-key-cost.sh <배수>   이벤트를 몇 배로 불려 잴지 정한다(1이면 그대로).
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
COPIES="${1:?이벤트를 몇 배로 불릴지 적는다(예: 1, 8)}"
PROBE_DATABASE=sort_key_probe
# 키 500개를 한 번에 찾으면 키마다의 오탐이 쌓인다. 0.01이면 거의 모든 그래뉼이 걸려 건너뛰지 못했다(160개 가운데 158개).
BLOOM_FALSE_POSITIVE_RATE=0.00001
BY_TRANSACTION="organization_id, environment_scope_id, transaction_id"
BY_USAGE="organization_id, environment_scope_id, type, customer_id, occurred_at, transaction_id"
TABLES="by_transaction by_usage by_usage_indexed"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"
source "$(dirname "$0")/queries.sh"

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

choose_measured_scope
clickhouse "DROP DATABASE IF EXISTS $PROBE_DATABASE"
clickhouse "CREATE DATABASE $PROBE_DATABASE"
trap 'clickhouse "DROP DATABASE IF EXISTS $PROBE_DATABASE"' EXIT
for table in $TABLES; do
  create_probe_table "$table"
  fill_probe_table "$table"
done

choose_customer_and_keys_from "$PROBE_DATABASE.by_transaction"

echo "배수 $COPIES"
for table in $TABLES; do
  report_table "$PROBE_DATABASE.$table"
done

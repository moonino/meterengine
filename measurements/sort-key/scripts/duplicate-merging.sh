#!/usr/bin/env bash
# 정렬 키 후보마다 같은 번호(transaction_id)의 이벤트가 병합 뒤에 몇 줄로 남는지 낸다. 몇 줄짜리 표만 만든다.
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
PROBE_DATABASE=sort_key_merging_probe
ORGANIZATION=00000000-0000-0000-0000-0000000000a1
ENVIRONMENT_SCOPE=00000000-0000-0000-0000-000000000000
CUSTOMER=00000000-0000-0000-0000-0000000000c1
ANOTHER_CUSTOMER=00000000-0000-0000-0000-0000000000c2
FIRST_OCCURRED_AT='2026-12-10 00:00:00'
LATER_SAME_MONTH='2026-12-11 00:00:00'
ANOTHER_MONTH='2027-01-10 00:00:00'
BY_TRANSACTION="organization_id, environment_scope_id, transaction_id"
BY_USAGE="organization_id, environment_scope_id, type, customer_id, occurred_at, transaction_id"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

create_probe_table() {
  clickhouse "CREATE TABLE $PROBE_DATABASE.$1
              (organization_id UUID, environment_scope_id UUID, transaction_id String, customer_id UUID,
               type LowCardinality(String), properties String,
               occurred_at DateTime64(6, 'UTC'), received_at DateTime64(6, 'UTC'))
              ENGINE = ReplacingMergeTree PARTITION BY toYYYYMM(occurred_at) ORDER BY ($2)"
}

# 한 번에 한 줄씩 넣는다. 한 번의 삽입 안에서 합쳐지지 않고 병합 때 합쳐지는지 보려는 것이다.
insert_event() {
  clickhouse "INSERT INTO $PROBE_DATABASE.$1 VALUES
              ('$ORGANIZATION', '$ENVIRONMENT_SCOPE', '$2', '$3', 'llm_request', '{\"tokens\": $5}', '$4', '$4')"
}

insert_cases() {
  insert_event "$1" same-event "$CUSTOMER" "$FIRST_OCCURRED_AT" 1
  insert_event "$1" same-event "$CUSTOMER" "$FIRST_OCCURRED_AT" 1
  insert_event "$1" later-in-month "$CUSTOMER" "$FIRST_OCCURRED_AT" 1
  insert_event "$1" later-in-month "$CUSTOMER" "$LATER_SAME_MONTH" 2
  insert_event "$1" another-customer "$CUSTOMER" "$FIRST_OCCURRED_AT" 1
  insert_event "$1" another-customer "$ANOTHER_CUSTOMER" "$FIRST_OCCURRED_AT" 2
  insert_event "$1" another-month "$CUSTOMER" "$FIRST_OCCURRED_AT" 1
  insert_event "$1" another-month "$CUSTOMER" "$ANOTHER_MONTH" 2
}

remaining_lines() {
  clickhouse "SELECT transaction_id, count(), arrayStringConcat(groupArray(properties), ' ') FROM $PROBE_DATABASE.$1 GROUP BY transaction_id ORDER BY transaction_id" | tr '\t' '|'
}

clickhouse "DROP DATABASE IF EXISTS $PROBE_DATABASE"
clickhouse "CREATE DATABASE $PROBE_DATABASE"
trap 'clickhouse "DROP DATABASE IF EXISTS $PROBE_DATABASE"' EXIT
create_probe_table by_transaction "$BY_TRANSACTION"
create_probe_table by_usage "$BY_USAGE"
for table in by_transaction by_usage; do
  insert_cases "$table"
  clickhouse "OPTIMIZE TABLE $PROBE_DATABASE.$table FINAL"
  echo "== $table: 번호|병합 뒤 남은 줄|남은 줄의 속성"
  remaining_lines "$table"
done

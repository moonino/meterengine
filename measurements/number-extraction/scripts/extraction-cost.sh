#!/usr/bin/env bash
# 속성의 숫자를 ClickHouse에서 꺼내는 방법마다, 한 달 사용량(고객과 속성 값 조합별 합)의 답과 걸린 시간을 낸다.
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
PROBE_DATABASE=number_extraction_probe
PROBE_TABLE="$PROBE_DATABASE.event_extracted"
RUNS_PER_QUERY=7
POSTGRES_RUNS=3
EVENT_TYPE=llm_request
SUMMED_PROPERTY=input_tokens
DIMENSION_PROPERTY=model
MONTH_START_UTC='2026-11-30 15:00:00'
MONTH_END_UTC='2026-12-31 15:00:00'
# 기존 시험이 소수 30자리(1E-30)까지 쓴다. ClickHouse의 십진수는 모두 합쳐 76자리가 끝이다.
DECIMAL_SCALE=30
JSON_NUMBER_TYPES="'Int64', 'UInt64', 'Double'"
JSON_SCALAR_TYPES="$JSON_NUMBER_TYPES, 'String', 'Bool'"
METHODS="JSON함수 글자그대로 꺼내둔글자 꺼내둔십진수"
# ClickHouse는 남은 메모리가 스레드당 1GiB에 못 미치면 조회 스레드를 줄인다. 3Gi 파드에서는 몇 MiB 차이로 2개와 1개를 오가서 잴 때는 끈다.
STEADY_THREADS="max_threads_min_free_memory_per_thread = 0"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

run_tag="number-extraction-$(date +%Y%m%d%H%M%S)"
organization=$(postgres "SELECT DISTINCT organization_id FROM event LIMIT 1")
environment_scope=$(postgres "SELECT DISTINCT environment_scope_id FROM event LIMIT 1")
received_before=$(clickhouse "SELECT toString(max(received_at)) FROM event")
scope="organization_id = '$organization' AND environment_scope_id = '$environment_scope' AND type = '$EVENT_TYPE' AND occurred_at >= toDateTime64('$MONTH_START_UTC', 6, 'UTC') AND occurred_at < toDateTime64('$MONTH_END_UTC', 6, 'UTC') AND received_at < toDateTime64('$received_before', 6, 'UTC')"
grouping="GROUP BY GROUPING SETS ((customer_id, dimension), (customer_id))"

# 넣을 때 꺼내 둔 열을 흉내 낸다. 클러스터의 값이 작은 정수뿐이라 ClickHouse의 JSON 함수로 채워도 값이 같다.
create_probe_table() {
  local numbers="arrayFilter(property -> JSONType(properties, property.1) IN ($JSON_NUMBER_TYPES), JSONExtractKeysAndValuesRaw(properties))"
  local scalars="arrayFilter(property -> JSONType(properties, property.1) IN ($JSON_SCALAR_TYPES), JSONExtractKeysAndValuesRaw(properties))"
  clickhouse "CREATE DATABASE IF NOT EXISTS $PROBE_DATABASE"
  clickhouse "DROP TABLE IF EXISTS $PROBE_TABLE"
  clickhouse "CREATE TABLE $PROBE_TABLE
              ENGINE = ReplacingMergeTree PARTITION BY toYYYYMM(occurred_at)
              ORDER BY (organization_id, environment_scope_id, transaction_id) AS
              SELECT organization_id, environment_scope_id, transaction_id, customer_id, type, properties, occurred_at, received_at,
                     CAST(mapFromArrays(arrayMap(property -> property.1, $numbers), arrayMap(property -> toDecimal256(property.2, $DECIMAL_SCALE), $numbers)),
                          'Map(LowCardinality(String), Decimal(76, $DECIMAL_SCALE))') AS decimal_values,
                     CAST(mapFromArrays(arrayMap(property -> property.1, $scalars), arrayMap(property -> property.2, $scalars)),
                          'Map(LowCardinality(String), String)') AS text_values
              FROM event FINAL"
}

usage_query() {
  local rows
  case "$1" in
    JSON함수) rows="SELECT customer_id, JSONExtractRaw(properties, '$DIMENSION_PROPERTY') AS dimension, toDecimal256(JSONExtractRaw(properties, '$SUMMED_PROPERTY'), $DECIMAL_SCALE) AS value FROM event FINAL WHERE $scope AND JSONType(properties, '$SUMMED_PROPERTY') IN ($JSON_NUMBER_TYPES)" ;;
    글자그대로) rows="SELECT customer_id, trimBoth(simpleJSONExtractRaw(properties, '$DIMENSION_PROPERTY')) AS dimension, toDecimal256OrNull(trimBoth(simpleJSONExtractRaw(properties, '$SUMMED_PROPERTY')), $DECIMAL_SCALE) AS value FROM event FINAL WHERE $scope AND value IS NOT NULL" ;;
    꺼내둔글자) rows="SELECT customer_id, text_values['$DIMENSION_PROPERTY'] AS dimension, toDecimal256(text_values['$SUMMED_PROPERTY'], $DECIMAL_SCALE) AS value FROM $PROBE_TABLE FINAL WHERE $scope AND mapContains(decimal_values, '$SUMMED_PROPERTY')" ;;
    꺼내둔십진수) rows="SELECT customer_id, text_values['$DIMENSION_PROPERTY'] AS dimension, decimal_values['$SUMMED_PROPERTY'] AS value FROM $PROBE_TABLE FINAL WHERE $scope AND mapContains(decimal_values, '$SUMMED_PROPERTY')" ;;
  esac
  echo "SELECT customer_id, dimension, sum(value) AS quantity FROM ($rows) $grouping"
}

# 지금 운영 코드(BillableMetricUsageRepository)가 합을 낼 때 보내는 SQL과 같은 꼴이다. 줄이면 시간이 절반으로 달라진다.
postgres_usage_query() {
  echo "WITH candidates AS (
          SELECT customer_id, properties -> '$SUMMED_PROPERTY' AS value,
                 COALESCE((SELECT jsonb_object_agg(dimension_property, properties -> dimension_property)
                           FROM unnest(ARRAY['$DIMENSION_PROPERTY']) AS dimension_property), '{}'::jsonb) AS dimension_values
          FROM event WHERE organization_id = '$organization' AND environment_scope_id = '$environment_scope' AND type = '$EVENT_TYPE'
            AND occurred_at >= '$MONTH_START_UTC+00' AND occurred_at < '$MONTH_END_UTC+00' AND received_at < '$received_before+00'
        ), eligible AS (
          SELECT *, CASE WHEN jsonb_typeof(value) = 'number' THEN value::text::numeric END AS numeric_value
          FROM candidates WHERE jsonb_typeof(value) = 'number'
        ), groups AS (
          SELECT customer_id, dimension_values, SUM(numeric_value) AS quantity
          FROM eligible GROUP BY GROUPING SETS ((customer_id, dimension_values), (customer_id))
        )
        SELECT count(*), sum(quantity) FROM groups"
}

answer() {
  clickhouse "SELECT count(), sum(quantity) FROM ($(usage_query "$1"))" | tr '\t' '|'
}

time_and_memory() {
  local comment="$run_tag-$1"
  for _ in $(seq "$RUNS_PER_QUERY"); do
    clickhouse "$(usage_query "$1") FORMAT Null SETTINGS log_comment = '$comment', $STEADY_THREADS"
  done
  clickhouse "SYSTEM FLUSH LOGS"
  clickhouse "SELECT concat('중앙값 ', toString(quantileExact(0.5)(query_duration_ms)), 'ms, 최소 ', toString(min(query_duration_ms)), 'ms, 메모리 ', toString(round(max(memory_usage) / 1048576)), 'MiB')
              FROM system.query_log WHERE type = 'QueryFinish' AND log_comment = '$comment'"
}

postgres_time() {
  kubectl -n "$NAMESPACE" exec postgres-0 -- psql -U meterengine -d "$POSTGRES_DATABASE" -At -c '\timing on' -c "$(postgres_usage_query)" \
    | awk '/^Time:/ {print $2 "ms"}'
}

create_probe_table
trap 'clickhouse "DROP DATABASE IF EXISTS $PROBE_DATABASE"' EXIT

expected_answer=$(postgres "$(postgres_usage_query)")
echo "이벤트 $(clickhouse "SELECT count() FROM event FINAL")건, 받은 시각 $received_before 전까지"
echo "PostgreSQL: 줄 수와 합 $expected_answer, 시간 $(for _ in $(seq "$POSTGRES_RUNS"); do postgres_time; done | tr '\n' ' ')"
for method in $METHODS; do
  if [ "$(answer "$method")" = "$expected_answer" ]; then verdict="맞음"; else verdict="틀림"; fi
  echo "$method: 답 $verdict, $(time_and_memory "$method")"
done
echo "열의 크기(압축): $(clickhouse "SELECT arrayStringConcat(groupArray(concat(name, ' ', formatReadableSize(data_compressed_bytes))), ', ') FROM system.columns WHERE database = '$PROBE_DATABASE' AND name IN ('properties', 'text_values', 'decimal_values')")"

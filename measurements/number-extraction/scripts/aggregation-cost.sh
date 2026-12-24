#!/usr/bin/env bash
# 한 달 사용량을 합이 아닌 집계(count_distinct, first, last, median, percentile)로 두 저장소에서 내어 답과 걸린 시간을 견준다. 답이 다르면 1로 끝난다.
# 쓰는 법: aggregation-cost.sh <count_distinct|first|last|median|percentile>
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
AGGREGATION="${1:?집계 이름을 준다: count_distinct, first, last, median, percentile}"
CLICKHOUSE_RUNS=7
POSTGRES_RUNS=3
EVENT_TYPE=llm_request
TARGET_PROPERTY=input_tokens
DIMENSION_PROPERTY=model
MONTH_START_UTC='2026-11-30 15:00:00'
MONTH_END_UTC='2026-12-31 15:00:00'
# event.sql의 decimal_properties가 약속하는 소수 자릿수다.
DECIMAL_SCALE=30
MEDIAN_PERCENTILE=50
MEASURED_PERCENTILE=95
DIFFERENCES_SHOWN=10
# ClickHouse는 남은 메모리가 스레드당 기준에 못 미치면 조회 스레드를 줄인다. 잴 때는 끈다.
STEADY_THREADS="max_threads_min_free_memory_per_thread = 0"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

NUMBERS_IN_POSTGRES="jsonb_typeof(value) = 'number'"
NUMBERS_IN_CLICKHOUSE="isNotNull(decimal_value) OR is_oversized"
# 자리의 아래 값, 위 값, 값의 수를 낸다. 사이를 메우는 계산은 ClickHouse 쪽에서는 Java가 하므로 여기서는 재료만 견준다.
postgres_position_values() {
  echo "(SELECT ordered[floor(position)::int + 1]::text || ' ' || ordered[ceil(position)::int + 1]::text || ' ' || cardinality(ordered)
         FROM (SELECT array_agg(numeric_value ORDER BY numeric_value) AS ordered) AS line,
              LATERAL (SELECT (cardinality(ordered) - 1) * $1::numeric * 0.01 AS position) AS place)"
}
clickhouse_position_values() {
  local ordered="arraySort(text -> toDecimal256(text, $DECIMAL_SCALE), groupArrayIf(target_text, isNotNull(decimal_value)))"
  local scaled="(toUInt256(count()) - 1) * $1"
  echo "concat(arrayElement($ordered, toUInt64(intDiv($scaled, 100)) + 1), ' ',
               arrayElement($ordered, toUInt64(intDiv($scaled, 100)) + 1 + ($scaled % 100 != 0)), ' ', toString(count()))"
}

# BillableMetricUsageRepository와 ClickHouseMetricUsageStore가 집계마다 쓰는 조건과 식이다.
case "$AGGREGATION" in
  count_distinct)
    postgres_filter="jsonb_typeof(value) IN ('number', 'string', 'boolean')"
    postgres_answer="COUNT(DISTINCT value)::text"
    clickhouse_filter="isNotNull(distinct_key) OR is_oversized"
    clickhouse_answer="toString(uniqExact(distinct_key))" ;;
  first)
    postgres_filter="$NUMBERS_IN_POSTGRES"
    postgres_answer="(array_agg(numeric_value ORDER BY occurred_at, transaction_id COLLATE \"C\"))[1]::text"
    clickhouse_filter="$NUMBERS_IN_CLICKHOUSE"
    clickhouse_answer="argMin(target_text, (occurred_at, transaction_id))" ;;
  last)
    postgres_filter="$NUMBERS_IN_POSTGRES"
    postgres_answer="(array_agg(numeric_value ORDER BY occurred_at DESC, transaction_id COLLATE \"C\" DESC))[1]::text"
    clickhouse_filter="$NUMBERS_IN_CLICKHOUSE"
    clickhouse_answer="argMax(target_text, (occurred_at, transaction_id))" ;;
  median|percentile)
    percentile=$([ "$AGGREGATION" = median ] && echo "$MEDIAN_PERCENTILE" || echo "$MEASURED_PERCENTILE")
    postgres_filter="$NUMBERS_IN_POSTGRES"
    postgres_answer="$(postgres_position_values "$percentile")"
    clickhouse_filter="$NUMBERS_IN_CLICKHOUSE"
    clickhouse_answer="$(clickhouse_position_values "$percentile")" ;;
  *) echo "모르는 집계다: ${AGGREGATION}" >&2; exit 2 ;;
esac

run_tag="aggregation-$AGGREGATION-$(date +%Y%m%d%H%M%S)"
organization=$(postgres "SELECT DISTINCT organization_id FROM event LIMIT 1")
environment_scope=$(postgres "SELECT DISTINCT environment_scope_id FROM event LIMIT 1")
received_before=$(clickhouse "SELECT toString(max(received_at)) FROM event")

# 한 줄은 고객, 조합의 값(고객 전체는 빈칸), 답이다.
postgres_groups() {
  echo "WITH candidates AS (
          SELECT customer_id, occurred_at, transaction_id, properties -> '$TARGET_PROPERTY' AS value,
                 COALESCE((SELECT jsonb_object_agg(dimension_property, properties -> dimension_property)
                           FROM unnest(ARRAY['$DIMENSION_PROPERTY']) AS dimension_property), '{}'::jsonb) AS dimension_values
          FROM event WHERE organization_id = '$organization' AND environment_scope_id = '$environment_scope' AND type = '$EVENT_TYPE'
            AND occurred_at >= '$MONTH_START_UTC+00' AND occurred_at < '$MONTH_END_UTC+00' AND received_at < '$received_before+00'
        ), eligible AS (
          SELECT *, CASE WHEN jsonb_typeof(value) = 'number' THEN value::text::numeric END AS numeric_value
          FROM candidates WHERE $postgres_filter
        )
        SELECT customer_id, CASE WHEN GROUPING(dimension_values) = 1 THEN '' ELSE (dimension_values -> '$DIMENSION_PROPERTY')::text END AS dimension,
               $postgres_answer AS answer
        FROM eligible GROUP BY GROUPING SETS ((customer_id, dimension_values), (customer_id))"
}

clickhouse_groups() {
  echo "SELECT customer_id, if(GROUPING(dimension_keys) = 1, '', any(dimension_texts)[1]) AS dimension, $clickhouse_answer AS answer,
               countIf(is_oversized) AS oversized_events
        FROM (
          SELECT customer_id, occurred_at, transaction_id,
                 property_texts['$TARGET_PROPERTY'] AS target_text,
                 has(oversized_number_properties, '$TARGET_PROPERTY') AS is_oversized,
                 if(has(decimal_properties, '$TARGET_PROPERTY'), toDecimal256OrNull(target_text, $DECIMAL_SCALE), NULL) AS decimal_value,
                 multiIf(isNotNull(decimal_value), toString(decimal_value),
                         startsWith(target_text, '\"') OR target_text IN ('true', 'false'), target_text, NULL) AS distinct_key,
                 arrayMap(name -> if(property_texts[name] = '', 'null', property_texts[name]), ['$DIMENSION_PROPERTY']) AS dimension_texts,
                 arrayMap(name -> if(has(decimal_properties, name),
                                     ifNull(toString(toDecimal256OrNull(property_texts[name], $DECIMAL_SCALE)), property_texts[name]),
                                     if(property_texts[name] = '', 'null', property_texts[name])), ['$DIMENSION_PROPERTY']) AS dimension_keys
          FROM event FINAL
          WHERE organization_id = '$organization' AND environment_scope_id = '$environment_scope' AND type = '$EVENT_TYPE'
            AND occurred_at >= toDateTime64('$MONTH_START_UTC', 6, 'UTC') AND occurred_at < toDateTime64('$MONTH_END_UTC', 6, 'UTC')
            AND received_at < toDateTime64('$received_before', 6, 'UTC')
        )
        WHERE $clickhouse_filter
        GROUP BY GROUPING SETS ((customer_id, dimension_keys), (customer_id))"
}

postgres_time() {
  kubectl -n "$NAMESPACE" exec postgres-0 -- psql -U meterengine -d "$POSTGRES_DATABASE" -At -c '\timing on' \
    -c "SELECT count(*) FROM ($(postgres_groups)) AS groups" | awk '/^Time:/ {print $2 "ms"}'
}

clickhouse_time_and_memory() {
  for _ in $(seq "$CLICKHOUSE_RUNS"); do
    clickhouse "$(clickhouse_groups) FORMAT Null SETTINGS log_comment = '$run_tag', $STEADY_THREADS"
  done
  clickhouse "SYSTEM FLUSH LOGS"
  clickhouse "SELECT concat('중앙값 ', toString(quantileExact(0.5)(query_duration_ms)), 'ms, 최소 ', toString(min(query_duration_ms)), 'ms, 메모리 ', toString(round(max(memory_usage) / 1048576)), 'MiB')
              FROM system.query_log WHERE type = 'QueryFinish' AND log_comment = '$run_tag'"
}

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
postgres "SELECT customer_id, dimension, answer FROM ($(postgres_groups)) AS groups" | LC_ALL=C sort > "$work/postgres"
clickhouse "SELECT customer_id, dimension, answer FROM ($(clickhouse_groups))" | tr '\t' '|' | LC_ALL=C sort > "$work/clickhouse"

echo "집계 ${AGGREGATION}, 이벤트 $(clickhouse "SELECT count() FROM event FINAL")건, 받은 시각 $received_before 전까지"
echo "범위를 넘는 숫자가 든 이벤트: $(clickhouse "SELECT sum(oversized_events) FROM ($(clickhouse_groups)) WHERE dimension = ''")건"
echo "PostgreSQL: $(wc -l < "$work/postgres" | tr -d ' ')줄, 시간 $(for _ in $(seq "$POSTGRES_RUNS"); do postgres_time; done | tr '\n' ' ')"
echo "ClickHouse: $(wc -l < "$work/clickhouse" | tr -d ' ')줄, $(clickhouse_time_and_memory)"
if diff "$work/postgres" "$work/clickhouse" > "$work/differences"; then
  echo "두 저장소의 답이 같다"
else
  echo "두 저장소의 답이 다르다. 다른 줄 $(grep -c '^[<>]' "$work/differences")개, 앞의 ${DIFFERENCES_SHOWN}줄:"
  grep '^[<>]' "$work/differences" | head -n "$DIFFERENCES_SHOWN"
  exit 1
fi

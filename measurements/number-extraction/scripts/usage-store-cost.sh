#!/usr/bin/env bash
# 한 달 사용량(고객과 속성 값 조합별 합)을 두 저장소의 운영 조회와 같은 꼴로 내어 답과 걸린 시간을 견준다. 답이 다르면 1로 끝난다.
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
CLICKHOUSE_RUNS=7
POSTGRES_RUNS=3
EVENT_TYPE=llm_request
SUMMED_PROPERTY=input_tokens
DIMENSION_PROPERTY=model
MONTH_START_UTC='2026-11-30 15:00:00'
MONTH_END_UTC='2026-12-31 15:00:00'
# event.sql의 decimal_properties가 약속하는 소수 자릿수다.
DECIMAL_SCALE=30
DIFFERENCES_SHOWN=10
# ClickHouse는 남은 메모리가 스레드당 기준에 못 미치면 조회 스레드를 줄인다. 잴 때는 끈다.
STEADY_THREADS="max_threads_min_free_memory_per_thread = 0"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

run_tag="usage-store-$(date +%Y%m%d%H%M%S)"
organization=$(postgres "SELECT DISTINCT organization_id FROM event LIMIT 1")
environment_scope=$(postgres "SELECT DISTINCT environment_scope_id FROM event LIMIT 1")
received_before=$(clickhouse "SELECT toString(max(received_at)) FROM event")

# BillableMetricUsageRepository가 합을 낼 때 보내는 SQL과 같은 꼴이다.
postgres_groups() {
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
          SELECT customer_id, dimension_values, GROUPING(dimension_values) = 1 AS is_total, SUM(numeric_value) AS quantity
          FROM eligible GROUP BY GROUPING SETS ((customer_id, dimension_values), (customer_id))
        )"
}

# ClickHouseMetricUsageStore가 보내는 SQL과 같은 꼴이다. 매개변수 자리에 값을 넣었다.
clickhouse_groups() {
  echo "SELECT customer_id, toUInt8(GROUPING(dimension_keys)) AS is_total, any(dimension_texts) AS dimension_texts,
               sum(decimal_value) AS decimal_sum, max(fraction_digits) AS sum_fraction_digits, countIf(is_oversized) AS oversized_events
        FROM (
          SELECT customer_id,
                 property_texts['$SUMMED_PROPERTY'] AS target_text,
                 has(oversized_number_properties, '$SUMMED_PROPERTY') AS is_oversized,
                 if(has(decimal_properties, '$SUMMED_PROPERTY'), toDecimal256OrNull(target_text, $DECIMAL_SCALE), NULL) AS decimal_value,
                 if(position(target_text, '.') = 0, 0, length(target_text) - position(target_text, '.')) AS fraction_digits,
                 arrayMap(name -> if(property_texts[name] = '', 'null', property_texts[name]), ['$DIMENSION_PROPERTY']) AS dimension_texts,
                 arrayMap(name -> if(has(decimal_properties, name),
                                     ifNull(toString(toDecimal256OrNull(property_texts[name], $DECIMAL_SCALE)), property_texts[name]),
                                     if(property_texts[name] = '', 'null', property_texts[name])), ['$DIMENSION_PROPERTY']) AS dimension_keys
          FROM event FINAL
          WHERE organization_id = '$organization' AND environment_scope_id = '$environment_scope' AND type = '$EVENT_TYPE'
            AND occurred_at >= toDateTime64('$MONTH_START_UTC', 6, 'UTC') AND occurred_at < toDateTime64('$MONTH_END_UTC', 6, 'UTC')
            AND received_at < toDateTime64('$received_before', 6, 'UTC')
        )
        WHERE isNotNull(decimal_value) OR is_oversized
        GROUP BY GROUPING SETS ((customer_id, dimension_keys), (customer_id))"
}

# 한 줄은 고객, 조합의 값(고객 전체는 빈칸), 합, 합의 소수 자릿수다.
postgres_lines() {
  postgres "$(postgres_groups)
            SELECT customer_id, CASE WHEN is_total THEN '' ELSE (dimension_values -> '$DIMENSION_PROPERTY')::text END,
                   trim_scale(quantity)::text, scale(quantity) FROM groups"
}

clickhouse_lines() {
  clickhouse "SELECT customer_id, if(is_total = 1, '', dimension_texts[1]), toString(decimal_sum), sum_fraction_digits
              FROM ($(clickhouse_groups))" | tr '\t' '|'
}

postgres_time() {
  kubectl -n "$NAMESPACE" exec postgres-0 -- psql -U meterengine -d "$POSTGRES_DATABASE" -At -c '\timing on' \
    -c "$(postgres_groups) SELECT count(*) FROM groups" | awk '/^Time:/ {print $2 "ms"}'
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
postgres_lines | LC_ALL=C sort > "$work/postgres"
clickhouse_lines | LC_ALL=C sort > "$work/clickhouse"

echo "이벤트 $(clickhouse "SELECT count() FROM event FINAL")건, 받은 시각 $received_before 전까지"
echo "범위를 넘는 숫자가 든 이벤트: $(clickhouse "SELECT sum(oversized_events) FROM ($(clickhouse_groups)) WHERE is_total = 1")건"
echo "PostgreSQL: $(wc -l < "$work/postgres" | tr -d ' ')줄, 시간 $(for _ in $(seq "$POSTGRES_RUNS"); do postgres_time; done | tr '\n' ' ')"
echo "ClickHouse: $(wc -l < "$work/clickhouse" | tr -d ' ')줄, $(clickhouse_time_and_memory)"
if diff "$work/postgres" "$work/clickhouse" > "$work/differences"; then
  echo "두 저장소의 답이 같다(값과 소수 자릿수까지)"
else
  echo "두 저장소의 답이 다르다. 다른 줄 $(grep -c '^[<>]' "$work/differences")개, 앞의 ${DIFFERENCES_SHOWN}줄:"
  grep '^[<>]' "$work/differences" | head -n "$DIFFERENCES_SHOWN"
  exit 1
fi

#!/usr/bin/env bash
# 받은 시각이 주어진 범위인 이벤트를 두 저장소에서 꺼내 건수와 월 사용량을 견준다. 다르면 1로 끝난다.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <받은 시각의 시작(포함)> <받은 시각의 끝(제외)>" >&2
  echo "예: $0 2026-12-23T19:22:00+09:00 2026-12-23T19:46:00+09:00" >&2
  exit 1
fi
RECEIVED_FROM="$1"
RECEIVED_BEFORE="$2"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
# 제품이 달을 가르는 시간대와 맞춘다.
MONTH_TIME_ZONE=Asia/Seoul
# 건수만 세는 줄의 속성 자리에 넣는 표시다.
EVERY_EVENT='*'
DIFFERENCES_SHOWN=10

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$(dirname "$0")/stores.sh"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# 한 줄은 월, 고객, 종류, 속성, 건수, 합이다. 숫자인 속성마다 합을 내므로 합과 건수로 세는 지표는 모두 여기서 갈린다.
postgres_usage() {
  postgres "
    WITH scoped AS (
      SELECT to_char(occurred_at AT TIME ZONE '$MONTH_TIME_ZONE', 'YYYY-MM') AS month, customer_id, type, properties
      FROM event
      WHERE received_at >= '$RECEIVED_FROM'::timestamptz AND received_at < '$RECEIVED_BEFORE'::timestamptz
    )
    SELECT month, customer_id, type, '$EVERY_EVENT', count(*), '' FROM scoped GROUP BY 1, 2, 3
    UNION ALL
    SELECT month, customer_id, type, property.key, count(*), trim_scale(sum(property.value::text::numeric))::text
    FROM scoped, jsonb_each(properties) AS property
    WHERE jsonb_typeof(property.value) = 'number'
    GROUP BY 1, 2, 3, 4"
}

clickhouse_window() {
  echo "received_at >= parseDateTime64BestEffort('$RECEIVED_FROM', 6, 'UTC') AND received_at < parseDateTime64BestEffort('$RECEIVED_BEFORE', 6, 'UTC')"
}

# FINAL로 같은 이벤트가 두 번 들어간 줄을 거르고 센다.
clickhouse_usage() {
  clickhouse "
    WITH scoped AS (
      SELECT formatDateTime(occurred_at, '%Y-%m', '$MONTH_TIME_ZONE') AS month, toString(customer_id) AS customer, type, properties
      FROM event FINAL
      WHERE $(clickhouse_window)
    )
    SELECT month, customer, type, '$EVERY_EVENT', count(), '' FROM scoped GROUP BY 1, 2, 3
    UNION ALL
    SELECT month, customer, type, property.1, count(), toString(sum(toDecimal128(property.2, 12)))
    FROM scoped ARRAY JOIN JSONExtractKeysAndValuesRaw(properties) AS property
    WHERE JSONType(properties, property.1) IN ('Int64', 'UInt64', 'Double')
    GROUP BY 1, 2, 3, 4" | tr '\t' '|'
}

events_by_month() {
  awk -F'|' -v every="$EVERY_EVENT" '$4 == every {count[$1] += $5} END {for (month in count) printf "%s %d건  ", month, count[month]}' "$1"
}

postgres_usage | LC_ALL=C sort > "$work/postgres"
clickhouse_usage | LC_ALL=C sort > "$work/clickhouse"

echo "받은 시각 $RECEIVED_FROM 이상 $RECEIVED_BEFORE 미만"
echo "PostgreSQL 월별 건수: $(events_by_month "$work/postgres")"
echo "ClickHouse 월별 건수: $(events_by_month "$work/clickhouse")"
echo "ClickHouse에 같은 이벤트로 두 번 들어가 있는 줄: $(clickhouse "SELECT count() - uniqExact(organization_id, environment_scope_id, transaction_id) FROM event WHERE $(clickhouse_window)")"
different_lines=$(diff "$work/postgres" "$work/clickhouse" | grep -c '^[<>]' || true)
echo "견준 줄(월, 고객, 종류, 속성마다 건수와 합): PostgreSQL $(wc -l < "$work/postgres" | tr -d ' '), ClickHouse $(wc -l < "$work/clickhouse" | tr -d ' '), 다른 줄 $different_lines"

if [ "$different_lines" -ne 0 ]; then
  echo "결과: 다르다. 앞의 ${DIFFERENCES_SHOWN}줄(<는 PostgreSQL, >는 ClickHouse)"
  diff "$work/postgres" "$work/clickhouse" | grep '^[<>]' | head -n "$DIFFERENCES_SHOWN" || true
  exit 1
fi
echo "결과: 같다"

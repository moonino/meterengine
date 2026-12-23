#!/usr/bin/env bash
# 두 저장소 옆에 지울 수 있는 복사본을 만든다. PostgreSQL 복사본은 이벤트를 준 배수로 불리고 ClickHouse 복사본은 빈 표로 둔다.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "사용법: $0 <이벤트를 몇 배로 불릴지>" >&2
  exit 1
fi
MULTIPLE="$1"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
EVENT_TABLE_DEFINITION="$REPOSITORY/backend/src/main/resources/clickhouse/event.sql"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"
source "$(dirname "$0")/copy.sh"

in_postgres_pod() {
  kubectl -n "$NAMESPACE" exec postgres-0 -- sh -c "$1"
}

# 표, 자료, 제약, 트리거를 그대로 옮긴다. 본 데이터베이스는 읽기만 한다.
copy_postgres_database() {
  postgres "CREATE DATABASE $COPY_POSTGRES_DATABASE" >/dev/null
  in_postgres_pod "pg_dump -U meterengine meterengine | psql -q -U meterengine -d $COPY_POSTGRES_DATABASE" >/dev/null
}

# 본 데이터베이스에서 따라온 진행 기록을 지워야 복사본에서 처음부터 옮긴다.
forget_copied_progress() {
  copy_postgres 'DELETE FROM event_backfill' >/dev/null
}

# transaction_id 뒤에 번호를 붙여 다른 이벤트로 만든다. 고객, 종류, 속성의 분포는 본 표와 같다.
add_events_once_more() {
  copy_postgres "
    INSERT INTO event (organization_id, transaction_id, customer_id, type, properties, occurred_at, environment_id, request_id, actor_type, actor_id)
    SELECT organization_id, transaction_id || '-copy-$1', customer_id, type, properties, occurred_at, environment_id, request_id, actor_type, actor_id
    FROM event
    WHERE transaction_id NOT LIKE '%-copy-%'" >/dev/null
}

create_clickhouse_copy() {
  clickhouse "CREATE DATABASE $COPY_CLICKHOUSE_DATABASE"
  kubectl -n "$NAMESPACE" exec -i "$CLICKHOUSE_POD" -c clickhouse -- \
    clickhouse-client --database "$COPY_CLICKHOUSE_DATABASE" --multiquery < "$EVENT_TABLE_DEFINITION"
}

if copy_exists; then
  echo "복사본이 이미 있다. drop-copy.sh로 지운 뒤 다시 만든다" >&2
  exit 1
fi
copy_postgres_database
forget_copied_progress
for ((addition = 2; addition <= MULTIPLE; addition++)); do
  add_events_once_more "$addition"
  echo "  ${addition}배: $(copy_postgres 'SELECT count(*) FROM event')건"
done
copy_postgres 'ANALYZE event' >/dev/null
create_clickhouse_copy
echo "PostgreSQL 복사본 $COPY_POSTGRES_DATABASE: 이벤트 $(copy_postgres 'SELECT count(*) FROM event')건, $(copy_postgres "SELECT pg_size_pretty(pg_total_relation_size('event'))")"
echo "ClickHouse 복사본 $COPY_CLICKHOUSE_DATABASE: 이벤트 $(copy_clickhouse 'SELECT count() FROM event')건"

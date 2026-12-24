#!/usr/bin/env bash
# 중복을 섞은 상시 부하를 걸고, 컨슈머가 넣기 전에 번호를 찾는 조회에 든 시간과 받은 뒤 저장까지의 평균을 낸다.
# 표의 정렬 키를 바꾸기 전과 뒤에 한 번씩 돌려 견준다.
# 쓰는 법: lookup-under-load.sh <실행 이름> <보낼 시간(초)>
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <실행 이름> <보낼 시간(초)>" >&2
  exit 1
fi
RUN_ID="$1"
LOAD_SECONDS="$2"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
export RESEND_PERIOD="${RESEND_PERIOD:-100}"
export RESEND_DELAY_SECONDS="${RESEND_DELAY_SECONDS:-5}"
APPLICATION_USER=meterengine
# ClickHouseEventStore가 번호를 찾을 때 보내는 조회의 앞머리다.
LOOKUP_QUERY_HEAD='SELECT DISTINCT organization_id, environment_scope_id, transaction_id'

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

# 앱의 계정이 이 실행 동안 보낸 조회 가운데 종류와 앞머리가 맞는 것의 횟수, 평균, p95, 다룬 행(조회는 읽은 행, 삽입은 넣은 행)의 평균이다.
application_queries() {
  clickhouse "SELECT concat(toString(count()), '번, 평균 ', toString(round(avg(query_duration_ms), 1)), 'ms, p95 ',
                            toString(round(quantile(0.95)(query_duration_ms), 1)), 'ms, 다룬 행 평균 ', toString(round(avg(read_rows))))
              FROM system.query_log
              WHERE type = 'QueryFinish' AND user = '$APPLICATION_USER' AND query_kind = '$1'
                AND event_time_microseconds >= toDateTime64('$started_at', 6, 'UTC')
                AND startsWith(trimLeft(query), '$2')"
}

echo "정렬 키: $(clickhouse "SELECT sorting_key FROM system.tables WHERE database = currentDatabase() AND name = 'event'")"
echo "이벤트 $(clickhouse 'SELECT count() FROM event FINAL')건, 활성 파트 $(clickhouse "SELECT count() FROM system.parts WHERE database = currentDatabase() AND table = 'event' AND active")개"
started_at=$(clickhouse "SELECT now64(6, 'UTC')")
delay_before=$(consumer_storage_delay)

BASE_URL="${BASE_URL:-http://localhost:28080}" \
  "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2>/dev/null | sed 's/^/부하 /'
wait_until_stored
delay_after=$(consumer_storage_delay)

clickhouse "SYSTEM FLUSH LOGS"
echo "받은 뒤 저장까지의 평균 $(mean_delay_between "$delay_before" "$delay_after")"
echo "번호 찾기: $(application_queries Select "$LOOKUP_QUERY_HEAD")"
echo "삽입: $(application_queries Insert 'INSERT INTO event')"
echo "이 실행의 이벤트: PostgreSQL $(postgres "SELECT count(*) FROM event WHERE starts_with(transaction_id, '${RUN_ID}-')"), ClickHouse $(clickhouse "SELECT count() FROM event FINAL WHERE startsWith(transaction_id, '${RUN_ID}-')")"

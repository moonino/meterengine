#!/usr/bin/env bash
# 앞서 보낸 이벤트를 섞어 다시 보내는 부하를 걸고, 저장된 건수가 고유한 번호 수와 같은지와 컨슈머가 가려낸 중복 수를 낸다.
# 건수나 중복 수가 맞지 않으면 1로 끝난다.
# 쓰는 법: resend-under-load.sh <실행 이름> <보낼 시간(초)>
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <실행 이름> <보낼 시간(초)>" >&2
  exit 1
fi
RUN_ID="$1"
LOAD_SECONDS="$2"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
# 수집 요청 100건마다 한 건을 다시 보내면 중복이 1%다.
export RESEND_PERIOD="${RESEND_PERIOD:-100}"
export RESEND_DELAY_SECONDS="${RESEND_DELAY_SECONDS:-5}"
CONSUME_COUNTER=meterengine_event_consume_total
WINDOW_COUNTER=meterengine_event_duplicate_window_total

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

# 컨슈머 파드들의 지표에서 이름과 result가 맞는 줄의 값을 더한다. 그 지표가 없는 판이면 0이다.
consumer_count() {
  local consumer
  for consumer in $(backend_pods | grep '^consumer-'); do
    metrics_of "$consumer"
  done | awk -v name="$1{" -v result="result=\"$2\"" 'index($1, name) == 1 && index($1, result) > 0 { sum += $2 } END { printf "%d", sum }'
}

# 창이 들어가기 전의 판에는 창의 지표가 없다. 그때 0을 "놓친 것이 없다"로 읽지 않게 가린다.
window_counter_lines() {
  local consumer
  for consumer in $(backend_pods | grep '^consumer-'); do
    metrics_of "$consumer"
  done | awk -v name="$WINDOW_COUNTER{" 'index($1, name) == 1 { lines++ } END { printf "%d", lines }'
}

duplicate_counts() {
  echo "$(consumer_count "$CONSUME_COUNTER" duplicate) $(consumer_count "$WINDOW_COUNTER" caught) $(consumer_count "$WINDOW_COUNTER" missed)"
}

# 부하의 출력에서 "이름: 보낸 요청 N, 실패 M" 꼴의 줄을 읽는다.
load_number() {
  awk -v line="$1" -v label="$2" 'index($0, line) == 1 { for (field = 1; field < NF; field++) if ($field == label) { gsub(",", "", $(field + 1)); print $(field + 1) } }' "$work/load.txt"
}

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

echo "전환 단계 $(postgres 'SELECT stage FROM event_store_transition'), 다시 보내는 주기 ${RESEND_PERIOD}건마다 한 건, 처음 보낸 뒤 ${RESEND_DELAY_SECONDS}초 지난 것"
read -r duplicates_before caught_before missed_before <<< "$(duplicate_counts)"

BASE_URL="${BASE_URL:-http://localhost:28080}" \
  "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2>/dev/null | tee "$work/load.txt" | sed 's/^/부하 /'
wait_until_stored
read -r duplicates_after caught_after missed_after <<< "$(duplicate_counts)"

sent="$(load_number 'ingest:' '요청')"
failed="$(load_number 'ingest:' '실패')"
resent="$(awk '$1 == "다시" { print $4 }' "$work/load.txt")"
if [ "$failed" != 0 ]; then
  echo "실패한 수집 요청이 ${failed}건 있어 고유한 번호 수를 알 수 없다" >&2
  exit 1
fi
unique=$((sent - resent))
prefix="${RUN_ID}-steady-"
in_postgres="$(postgres "SELECT count(*) FROM event WHERE starts_with(transaction_id, '$prefix')")"
in_clickhouse="$(clickhouse "SELECT count() FROM event FINAL WHERE startsWith(transaction_id, '$prefix')")"
rows_in_clickhouse="$(clickhouse "SELECT count() FROM event WHERE startsWith(transaction_id, '$prefix')")"
duplicates=$((duplicates_after - duplicates_before))

echo "보낸 수집 요청 ${sent}, 그 가운데 다시 보낸 것 ${resent}, 고유한 번호 ${unique}"
echo "저장된 이벤트: PostgreSQL ${in_postgres}, ClickHouse ${in_clickhouse}(합치기 전의 줄 수 ${rows_in_clickhouse})"
if [ "$(window_counter_lines)" = 0 ]; then
  echo "컨슈머가 가려낸 중복 ${duplicates}(이 판의 컨슈머에는 중복 확인 창의 지표가 없다)"
else
  echo "컨슈머가 가려낸 중복 ${duplicates}(창이 가려낸 것 $((caught_after - caught_before)), 창이 놓쳐 저장소가 가려낸 것 $((missed_after - missed_before)))"
fi

if [ "$in_postgres" != "$unique" ] || [ "$in_clickhouse" != "$unique" ]; then
  echo "저장된 건수가 고유한 번호 수와 다르다" >&2
  exit 1
fi
if [ "$duplicates" != "$resent" ]; then
  echo "가려낸 중복 수가 다시 보낸 수와 다르다" >&2
  exit 1
fi
echo "저장된 건수가 고유한 번호 수와 같고, 가려낸 중복 수가 다시 보낸 수와 같다"

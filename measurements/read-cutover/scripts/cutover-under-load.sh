#!/usr/bin/env bash
# 수집 부하와 사용량 조회를 멈추지 않은 채 단계 2, 3, 2, 3으로 옮기며, 구간마다 조회 시간, 실패, 비교 결과를 낸다.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "사용법: $0 <구간마다 둘 시간(초)>" >&2
  exit 1
fi
SECTION_SECONDS="$1"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
STAGES="2 3 2 3"
SECTION_COUNT=4
# 단계를 바꾸고 모든 파드가 읽을 때까지와 지표를 읽는 시간이다. 부하가 마지막 구간보다 먼저 끝나지 않게 더한다.
SECONDS_TO_CHANGE_STAGE=20
READ_TIMEOUT_SECONDS=30
RUN_ID="read-cutover-$(date +%m%d-%H%M%S)"
RESULTS="$REPOSITORY/measurements/read-cutover/results/raw/$RUN_ID"

source "$REPOSITORY/measurements/cluster-baseline/target.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"
source "$REPOSITORY/measurements/shadow-read/scripts/shadow-reads.sh"

mkdir -p "$RESULTS"
# 사용량 조회와 같은 KST 기준의 달이다.
month=$(TZ=Asia/Seoul date +%Y-%m)

# 한 줄에 보낸 시각(초), 조회 이름, 상태 코드, 걸린 시간을 남긴다. 응답이 없으면 코드가 000이다.
read_once() {
  local sent_at
  sent_at=$(date +%s)
  echo "$sent_at $1 $(curl -s -o /dev/null -m "$READ_TIMEOUT_SECONDS" -w '%{http_code} %{time_total}' \
    -H "Authorization: Bearer $API_KEY" "$BASE_URL$2" || true)"
}

read_until_stopped() {
  while true; do
    read_once usage "/v1/usage?month=$month"
    read_once draft_invoices "/v1/invoices/draft?month=$month"
  done >> "$RESULTS/reads.txt"
}

# 정한 시각 사이에 보낸 조회의 수, 200이 아닌 응답의 수, 걸린 시간의 중앙값과 최대를 낸다.
summary_of_reads() {
  local name="$1" from="$2" to="$3"
  awk -v name="$name" -v from="$from" -v to="$to" '$2 == name && $1 >= from && $1 < to {print $4, $3}' "$RESULTS/reads.txt" | sort -n |
    awk -v name="$name" '
      { seconds[NR] = $1; if ($2 != 200) failed++ }
      END {
        if (NR == 0) { print name ": 조회 0"; exit }
        median = NR % 2 ? seconds[(NR + 1) / 2] : (seconds[NR / 2] + seconds[NR / 2 + 1]) / 2
        printf "%s: 조회 %d, 실패 %d, 중앙값 %.2f초, 최대 %.2f초\n", name, NR, failed, median, seconds[NR]
      }'
}

node_cpu() {
  kubectl top nodes -l "meterengine/node=$1" --no-headers | awk -v role="$1" '{printf "%s %s ", role, $3}'
}

stop_everything() {
  kill "$reader" "$load" 2> /dev/null || true
  # 끝나거나 도중에 멈추면 단계를 시작할 때의 값으로 돌려 둔다.
  change_stage "$stage_at_start" > /dev/null
}

measure_section() {
  local number="$1" stage="$2" asked_at from to before
  asked_at=$(date +%s)
  change_stage "$stage" > /dev/null
  wait_until_every_pod_reads "$stage"
  from=$(date +%s)
  before=$(shadow_read_counts)
  sleep "$SECTION_SECONDS"
  to=$(date +%s)
  echo "== ${number}번째 구간, 단계 ${stage} (모든 파드가 읽기까지 $((from - asked_at))초)"
  summary_of_reads usage "$from" "$to"
  summary_of_reads draft_invoices "$from" "$to"
  echo "비교 결과: $(shadow_reads_between "$before" "$(shadow_read_counts)")"
  echo "노드 CPU: $(node_cpu app) $(node_cpu db) $(node_cpu clickhouse)"
}

stage_at_start=$(postgres 'SELECT stage FROM event_store_transition')
counts_at_start=$(shadow_read_counts)
echo "실행 $RUN_ID, 조회하는 달 ${month}, 이벤트 $(postgres 'SELECT count(*) FROM event')건"

"$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" \
  "$((SECTION_COUNT * (SECTION_SECONDS + SECONDS_TO_CHANGE_STAGE)))" > "$RESULTS/load.txt" 2> /dev/null &
load=$!
read_until_stopped &
reader=$!
trap stop_everything EXIT

number=0
for stage in $STAGES; do
  number=$((number + 1))
  measure_section "$number" "$stage"
done

kill "$reader"
wait "$load"
wait_until_stored
wait_until_compared
echo "== 전체 (단계를 바꾸는 순간 포함)"
summary_of_reads usage 0 "$(date +%s)"
summary_of_reads draft_invoices 0 "$(date +%s)"
echo "비교 결과: $(shadow_reads_between "$counts_at_start" "$(shadow_read_counts)")"
sed 's/^/부하 /' "$RESULTS/load.txt"
echo "이벤트 $(postgres 'SELECT count(*) FROM event')건(PostgreSQL), $(clickhouse 'SELECT count() FROM event FINAL')건(ClickHouse)"

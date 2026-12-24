#!/usr/bin/env bash
# 그림자 조회를 켠 채 수집 부하를 걸고, 부하 중과 부하가 멈춘 뒤에 이번 달 사용량을 조회해 견준 결과의 건수를 낸다.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "사용법: $0 <부하를 걸 시간(초)>" >&2
  exit 1
fi
LOAD_SECONDS="$1"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
SHADOW_READ=2
READS_AFTER_LOAD=3
DIFFERENCE_LOG="그림자 조회가 다르다"
RUN_ID="shadow-read-under-load-$(date +%H%M%S)"

source "$REPOSITORY/measurements/cluster-baseline/target.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"
source "$REPOSITORY/measurements/shadow-read/scripts/shadow-reads.sh"

# 사용량 조회와 같은 KST 기준의 달이다.
month=$(TZ=Asia/Seoul date +%Y-%m)

read_usage() {
  curl -s -o /dev/null -w '%{http_code} %{time_total}\n' -H "Authorization: Bearer $API_KEY" "$BASE_URL/v1/usage?month=$month"
}

stage_at_start=$(postgres 'SELECT stage FROM event_store_transition')
# 도중에 멈춰도 단계를 시작할 때의 값으로 돌려 둔다.
trap 'change_stage "$stage_at_start" > /dev/null' EXIT

change_stage "$SHADOW_READ" > /dev/null
wait_until_every_pod_reads "$SHADOW_READ"
started_at=$(date -u +%Y-%m-%dT%H:%M:%SZ)
echo "이벤트 $(postgres 'SELECT count(*) FROM event')건, 조회하는 달 ${month}"

before_load=$(shadow_read_counts)
"$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2> /dev/null | sed 's/^/부하 /' &
load=$!
reads_under_load=0
while kill -0 "$load" 2> /dev/null; do
  read_usage > /dev/null
  reads_under_load=$((reads_under_load + 1))
done
wait "$load"
wait_until_compared
after_load=$(shadow_read_counts)
echo "부하 중: 조회 ${reads_under_load}번, 견준 결과 $(shadow_reads_between "$before_load" "$after_load")"

wait_until_stored
for _ in $(seq "$READS_AFTER_LOAD"); do
  read_usage > /dev/null
done
wait_until_compared
echo "부하가 멈춘 뒤: 조회 ${READS_AFTER_LOAD}번, 견준 결과 $(shadow_reads_between "$after_load" "$(shadow_read_counts)")"
echo "이벤트 $(postgres 'SELECT count(*) FROM event')건(PostgreSQL), $(clickhouse 'SELECT count() FROM event FINAL')건(ClickHouse)"

echo "다르다고 남긴 로그의 처음 한 줄:"
for pod in $(backend_pods | grep '^api-'); do
  kubectl -n "$NAMESPACE" logs "$pod" --since-time="$started_at" | grep "$DIFFERENCE_LOG" || true
done | head -1 | cut -c1-600

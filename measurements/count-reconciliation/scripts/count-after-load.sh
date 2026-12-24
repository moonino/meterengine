#!/usr/bin/env bash
# 부하를 건 뒤, 수집 서버가 받았다고 답한 건수가 저장, 중복, 거절, DLQ의 건수를 더한 값과 같은지 본다.
# 다르면 1로 끝난다.
# 쓰는 법: count-after-load.sh <실행 이름> <보낼 시간(초)>
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <실행 이름> <보낼 시간(초)>" >&2
  exit 1
fi
RUN_ID="$1"
LOAD_SECONDS="$2"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
# 네 칸이 모두 0이 아니어야 식의 칸마다 세는지 드러난다. 중복 1%와 없는 고객 2%를 섞는다.
export RESEND_PERIOD="${RESEND_PERIOD:-100}"
export RESEND_DELAY_SECONDS="${RESEND_DELAY_SECONDS:-5}"
export UNKNOWN_CUSTOMER_PERIOD="${UNKNOWN_CUSTOMER_PERIOD:-50}"
CONSUME_COUNTER=meterengine_event_consume_total
# 받은 뒤에 컨슈머가 남기는 거절이다. 수집 서버가 400으로 돌려보내며 남기는 거절은 받은 건수에 들지 않는다.
REJECTIONS_AFTER_ACCEPTANCE="'customer_not_found', 'customer_archived'"
DEAD_LETTER_TOPIC=event.dlq
KAFKA_POD=kafka-0
KAFKA_BOOTSTRAP=localhost:9092
SETTLE_TIMEOUT_SECONDS=120
SETTLE_POLL_SECONDS=5

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

# 토픽의 파티션마다 끝 오프셋을 더한다. 지금까지 그 토픽에 들어온 메시지 수다.
dead_letters() {
  kubectl -n "$NAMESPACE" exec "$KAFKA_POD" -- /opt/kafka/bin/kafka-get-offsets.sh \
    --bootstrap-server "$KAFKA_BOOTSTRAP" --topic "$DEAD_LETTER_TOPIC" 2>/dev/null |
    awk -F: '{ sum += $3 } END { printf "%d", sum }'
}

duplicates() {
  consumer_count "$CONSUME_COUNTER" duplicate
}

# 컨슈머가 다시 뜨면 지표가 0부터 시작해 앞뒤의 차이를 쓸 수 없다. 이름과 재시작 수로 같은 프로세스인지 본다.
consumer_processes() {
  kubectl -n "$NAMESPACE" get pods -l app.kubernetes.io/component=consumer \
    -o jsonpath='{range .items[*]}{.metadata.name}:{.status.containerStatuses[0].restartCount}{" "}{end}'
}

stored_in_clickhouse() {
  clickhouse "SELECT count() FROM event FINAL WHERE startsWith(transaction_id, '$1')"
}

rejections_after_acceptance() {
  postgres "SELECT count(*) FROM event_rejection WHERE starts_with(transaction_id, '$1') AND error_code IN ($REJECTIONS_AFTER_ACCEPTANCE)"
}

# 부하의 출력에서 "이름: 보낸 요청 N, 실패 M" 꼴의 줄을 읽는다.
load_number() {
  awk -v line="$1" -v label="$2" 'index($0, line) == 1 { for (field = 1; field < NF; field++) if ($field == label) { gsub(",", "", $(field + 1)); print $(field + 1) } }' "$work/load.txt"
}

# "다시 보낸 요청 N"처럼 수가 맨 끝에 있는 줄을 첫 낱말로 찾아 읽는다.
load_line_count() {
  awk -v first="$1" '$1 == first { print $NF }' "$work/load.txt"
}

count_outcomes() {
  stored="$(stored_in_clickhouse "$prefix")"
  rejected="$(rejections_after_acceptance "$prefix")"
  duplicated=$(($(duplicates) - duplicates_before))
  dead_lettered=$(($(dead_letters) - dead_letters_before))
  accounted=$((stored + duplicated + rejected + dead_lettered))
}

# 컨슈머가 밀린 것을 다 읽을 때까지 기다린다. 끝내 맞지 않으면 그때의 수로 판정한다.
wait_until_accounted() {
  local waited=0
  count_outcomes
  while [ "$accounted" != "$accepted" ] && [ "$waited" -lt "$SETTLE_TIMEOUT_SECONDS" ]; do
    sleep "$SETTLE_POLL_SECONDS"
    waited=$((waited + SETTLE_POLL_SECONDS))
    count_outcomes
  done
}

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
prefix="${RUN_ID}-steady-"

echo "전환 단계 $(postgres 'SELECT stage FROM event_store_transition'), 다시 보내는 주기 ${RESEND_PERIOD}건마다 한 건, 없는 고객 ${UNKNOWN_CUSTOMER_PERIOD}건마다 한 건"
consumers_before="$(consumer_processes)"
duplicates_before="$(duplicates)"
dead_letters_before="$(dead_letters)"

BASE_URL="${BASE_URL:-http://localhost:28080}" \
  "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2>/dev/null | tee "$work/load.txt" | sed 's/^/부하 /'

sent="$(load_number 'ingest:' '요청')"
failed="$(load_number 'ingest:' '실패')"
accepted=$((sent - failed))
wait_until_accounted

if [ "$(consumer_processes)" != "$consumers_before" ]; then
  echo "재는 동안 컨슈머가 다시 떠서 중복의 수를 알 수 없다" >&2
  exit 1
fi

echo "받았다고 답한 요청 ${accepted}(보낸 요청 ${sent}, 실패 ${failed})"
echo "저장 ${stored}, 가려낸 중복 ${duplicated}, 거절 기록 ${rejected}, DLQ ${dead_lettered}. 합 ${accounted}"
echo "보낸 쪽이 센 값: 다시 보낸 요청 $(load_line_count '다시'), 없는 고객으로 보낸 요청 $(load_line_count '없는')"

if [ "$accounted" -lt "$accepted" ]; then
  echo "합이 받았다고 답한 건수보다 $((accepted - accounted))건 적다. 받고서 어디에도 남지 않은 이벤트가 있다" >&2
  exit 1
fi
if [ "$accounted" -gt "$accepted" ]; then
  echo "합이 받았다고 답한 건수보다 $((accounted - accepted))건 많다. 이 부하가 보내지 않은 것이 섞였다" >&2
  exit 1
fi
echo "받았다고 답한 건수가 저장, 중복, 거절, DLQ의 합과 같다"

#!/usr/bin/env bash
# 이벤트 표를 잃은 사고를 시험용 환경에서 만들고, 복구 절차를 한 단계씩 더해 가며 되살린 이벤트를 원래 것과 비교한다.
# 도는 앱의 표, 토픽, Redis는 건드리지 않는다. 절차를 모두 지킨 마지막 복구가 원래와 다르면 1로 끝난다.
# 쓰는 법: drill.sh
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/recovery-drill/scripts/environment.sh"
trap delete_environment EXIT

BEFORE_BACKUP=1000
AFTER_BACKUP=900
OF_ARCHIVED_CUSTOMER=100
WHILE_LOST=500
RESENT=50
# 백업을 시작하기 조금 전부터 다시 읽는다. 겹친 이벤트는 컨슈머가 ClickHouse에서 번호를 찾아 거른다.
REREAD_MARGIN_MS=10000

api() {
  curl -fsS -X "$1" "$BASE_URL$2" -H "Authorization: Bearer $API_KEY" -H 'Content-Type: application/json' "${@:3}"
}
new_customer() {
  api POST /v1/customers -d "{\"name\":\"$1\"}" | python3 -c 'import json, sys; print(json.load(sys.stdin)["id"])'
}
send() {
  python3 "$REPOSITORY/measurements/recovery-drill/scripts/send_events.py" "$BASE_URL" "$@"
}
backup_secret() {
  k get secret clickhouse-backup -o jsonpath="{.data.$1}" | base64 -d
}
# 실패하면 클라이언트가 쿼리를 키까지 찍는다. 오류의 첫 부분만 보인다.
with_backup() {
  local output
  if ! output="$(clickhouse 2>&1 <<< "$1('$(backup_secret BACKUP_URL)/$backup_name', '$(backup_secret AWS_ACCESS_KEY_ID)', '$(backup_secret AWS_SECRET_ACCESS_KEY)')")"; then
    echo "백업이나 복구에 실패했다: ${output%%(query:*}" >&2
    exit 1
  fi
}

lose_table() {
  echo "DROP TABLE $DRILL_DATABASE.event SYNC" | clickhouse
}
restore_backup() {
  with_backup "RESTORE TABLE $DRILL_DATABASE.event FROM S3"
}
rewind_bookmark() {
  kafka_tool kafka-consumer-groups.sh --group "$DRILL" --topic "$DRILL_TOPIC" --reset-offsets --to-datetime "$reread_from" --execute >/dev/null
}
forget_recent_numbers() {
  drill_redis flushdb >/dev/null
}

# 속성을 담은 순서는 서버를 켤 때마다 달라지고 뜻이 없다. 순서를 맞춘 뒤 비교한다.
COMPARABLE="* REPLACE (mapSort(property_texts) AS property_texts)"

# 원래 있던 이벤트와 모든 열을 비교한다. 잃은 동안 받은 이벤트는 원래 표에 없어 건수로 본다.
report() {
  local missing different lost_time duplicated
  missing="$(echo "SELECT count() FROM $DRILL_DATABASE.expected WHERE transaction_id NOT IN (SELECT transaction_id FROM $DRILL_DATABASE.event)" | clickhouse)"
  different="$(echo "SELECT count() FROM (SELECT $COMPARABLE FROM $DRILL_DATABASE.event FINAL WHERE transaction_id IN (SELECT transaction_id FROM $DRILL_DATABASE.expected) EXCEPT SELECT $COMPARABLE FROM $DRILL_DATABASE.expected)" | clickhouse)"
  lost_time="$(echo "SELECT $WHILE_LOST - uniqExact(transaction_id) FROM $DRILL_DATABASE.event WHERE startsWith(transaction_id, 'lost-')" | clickhouse)"
  duplicated="$(echo "SELECT count() - uniqExact(transaction_id) FROM $DRILL_DATABASE.event FINAL" | clickhouse)"
  echo "$1 | 빠진 것: 사고 전 ${missing}건, 잃은 동안 ${lost_time}건 | 겹친 것 ${duplicated}건 | 내용이 다른 것 ${different}건"
  if [ "$different" != 0 ]; then
    show_differences
  fi
  [ "$missing $lost_time $duplicated $different" = "0 0 0 0" ]
}

# 내용이 다른 이벤트에서 어느 열이 다른지와 그 값 하나를 낸다.
show_differences() {
  local column
  for column in $(echo "SELECT name FROM system.columns WHERE database = '$DRILL_DATABASE' AND table = 'event' ORDER BY position" | clickhouse); do
    echo "SELECT '  다른 열 $column', count(), any(toString(original.$column)), any(toString(restored.$column))
      FROM (SELECT $COMPARABLE FROM $DRILL_DATABASE.expected) AS original INNER JOIN (SELECT $COMPARABLE FROM $DRILL_DATABASE.event FINAL) AS restored USING (transaction_id)
      WHERE toString(original.$column) IS DISTINCT FROM toString(restored.$column) HAVING count() > 0" | clickhouse
  done
}

echo "시험 환경을 만든다"
delete_environment
create_environment
active="$(new_customer '복구 시험 고객')"
archived="$(new_customer '보관할 고객')"

send before 0 "$BEFORE_BACKUP" "$active"
wait_until "백업 전 이벤트 저장" has_stored "$BEFORE_BACKUP"
backup_started_ms="$(python3 -c 'import time; print(int(time.time() * 1000))')"
reread_from="$(python3 -c 'import sys; from datetime import datetime, timezone; print(datetime.fromtimestamp(int(sys.argv[1]) / 1000, timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.000"))' "$((backup_started_ms - REREAD_MARGIN_MS))")"
backup_name="drill-$(date -u +%Y%m%dT%H%M%SZ)"
with_backup "BACKUP TABLE $DRILL_DATABASE.event TO S3"
echo "백업했다: ${BEFORE_BACKUP}건"

send after 0 "$AFTER_BACKUP" "$active"
send archived 0 "$OF_ARCHIVED_CUSTOMER" "$archived"
send before 0 "$RESENT" "$active"
wait_until "백업 뒤 이벤트 저장" has_stored "$((BEFORE_BACKUP + AFTER_BACKUP + OF_ARCHIVED_CUSTOMER))"
wait_until "다시 보낸 이벤트 읽기" has_read_everything
api DELETE "/v1/customers/$archived" >/dev/null
echo "CREATE TABLE $DRILL_DATABASE.expected AS $DRILL_DATABASE.event; INSERT INTO $DRILL_DATABASE.expected SELECT * FROM $DRILL_DATABASE.event FINAL" | clickhouse
echo "백업 뒤에 더 받았다: $((AFTER_BACKUP + OF_ARCHIVED_CUSTOMER))건. 그 가운데 ${OF_ARCHIVED_CUSTOMER}건의 고객은 그 뒤에 보관했다"

lose_table
send lost 0 "$WHILE_LOST" "$active"
sleep 5
echo "표를 지웠다. 그동안 보낸 ${WHILE_LOST}건은 모두 받았고, 컨슈머가 읽지 않고 남긴 것은 $(unread_count)건이다"

echo "복구한 방법 | 결과"
stop_server
restore_backup
start_server
wait_until "끝까지 읽기" has_read_everything
report "1. 백업 복사만" || true

stop_server
lose_table
restore_backup
rewind_bookmark
start_server
wait_until "끝까지 읽기" has_read_everything
report "2. 백업 복사, 책갈피 되돌리기" || true

stop_server
lose_table
restore_backup
rewind_bookmark
forget_recent_numbers
start_server
wait_until "끝까지 읽기" has_read_everything
report "3. 백업 복사, 책갈피 되돌리기, Redis 비우기" || true

api POST "/v1/customers/$archived/restorations" >/dev/null
stop_server
lose_table
restore_backup
rewind_bookmark
forget_recent_numbers
start_server
wait_until "끝까지 읽기" has_read_everything
report "4. 3번에 더해, 백업 뒤에 보관한 고객을 먼저 복원"

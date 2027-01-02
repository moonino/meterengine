#!/usr/bin/env bash
# S3의 백업 하나를 별도 데이터베이스(restore_check)에 되살리고, 백업한 때까지의 이벤트가 지금 표와 같은지 비교한다.
# 쓰는 표는 건드리지 않는다. 쓰기: restore-event-check.sh <백업 이름, 예: event-20270101T040000Z-x7k2p>
set -euo pipefail

source "$(dirname "$0")/env.sh"
BACKUP_NAME="${1:?백업 이름이 필요하다}"
CLICKHOUSE_POD=chi-meterengine-events-0-0-0
# 병합 전의 겹친 줄에 흔들리지 않게 FINAL로 읽고, 모든 열을 해시해 합친다.
CONTENT="count(), sum(cityHash64(*))"

clickhouse() {
  kubectl -n "$NAMESPACE" exec -i "$CLICKHOUSE_POD" -c clickhouse -- clickhouse-client --multiquery
}
backup_secret() {
  kubectl -n "$NAMESPACE" get secret clickhouse-backup -o jsonpath="{.data.$1}" | base64 -d
}

echo "DROP DATABASE IF EXISTS restore_check SYNC; CREATE DATABASE restore_check;" | clickhouse
# 실패하면 클라이언트가 쿼리를 키까지 찍는다. 오류의 첫 부분만 보인다.
if ! output="$(clickhouse 2>&1 <<SQL
RESTORE TABLE default.event AS restore_check.event
FROM S3('$(backup_secret BACKUP_URL)/$BACKUP_NAME', '$(backup_secret AWS_ACCESS_KEY_ID)', '$(backup_secret AWS_SECRET_ACCESS_KEY)')
SQL
)"; then
  echo "복구하지 못했다: ${output%%(query:*}" >&2
  exit 1
fi

restored="$(echo "SELECT $CONTENT FROM restore_check.event FINAL" | clickhouse)"
current="$(echo "SELECT $CONTENT FROM default.event FINAL WHERE received_at <= (SELECT max(received_at) FROM restore_check.event)" | clickhouse)"
echo "되살린 것(건수, 내용의 해시): $restored"
echo "지금 표의 같은 때까지:        $current"
if [ "$restored" != "$current" ]; then
  echo "되살린 이벤트가 지금 표와 다르다" >&2
  exit 1
fi
echo "되살린 이벤트가 지금 표와 같다"

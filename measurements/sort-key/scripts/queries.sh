# 정렬 키를 견줄 때 표마다 보내는 다섯 조회와 그 시간을 재는 함수. 이 폴더의 스크립트가 source로 읽는다.
# env.sh와 measurements/dual-write/scripts/stores.sh를 먼저 읽어야 한다. 표는 "데이터베이스.표"로 준다.
RUNS_PER_QUERY=7
SUMMED_PROPERTY=input_tokens
DIMENSION_PROPERTY=model
COMMON_TYPE=llm_request
RARE_TYPE=network_traffic
RARE_TYPE_PROPERTY=egress_gb
MONTH_START_UTC='2026-11-30 15:00:00'
MONTH_END_UTC='2026-12-31 15:00:00'
# 컨슈머가 한 번에 받는 묶음의 상한이다. 이 수만큼의 키를 한 번에 찾는다.
LOOKUP_KEYS=500
# 표에서 찾을 키를 고르게 뽑으려고 해시의 나머지로 거른다.
LOOKUP_SAMPLING_DIVISOR=997
# ClickHouse는 남은 메모리가 스레드당 1GiB에 못 미치면 조회 스레드를 줄인다. 3Gi 파드에서는 몇 MiB 차이로 2개와 1개를 오가서 잴 때는 끈다.
STEADY_THREADS="max_threads_min_free_memory_per_thread = 0"
QUERIES="한달사용량 한고객사용량 드문종류사용량 있는키찾기 없는키찾기"

choose_measured_scope() {
  run_tag="sort-key-$(date +%Y%m%d%H%M%S)"
  organization=$(postgres "SELECT DISTINCT organization_id FROM event LIMIT 1")
  environment_scope=$(postgres "SELECT DISTINCT environment_scope_id FROM event LIMIT 1")
  scope="organization_id = '$organization' AND environment_scope_id = '$environment_scope'"
  month="occurred_at >= toDateTime64('$MONTH_START_UTC', 6, 'UTC') AND occurred_at < toDateTime64('$MONTH_END_UTC', 6, 'UTC')"
}

# 번호 순으로 뽑으면 이웃한 번호만 모여 번호 순 정렬 키에 유리해진다. 해시 순으로 뽑아 표 전체에 흩어지게 한다.
choose_customer_and_keys_from() {
  one_customer=$(clickhouse "SELECT customer_id FROM $1 WHERE type = '$COMMON_TYPE' LIMIT 1")
  stored_keys=$(clickhouse "SELECT groupArray(transaction_id) FROM (SELECT transaction_id FROM $1 WHERE cityHash64(transaction_id) % $LOOKUP_SAMPLING_DIVISOR = 0 ORDER BY cityHash64(transaction_id) LIMIT $LOOKUP_KEYS)")
  absent_keys="arrayMap(number -> concat('absent-', toString(number)), range($LOOKUP_KEYS))"
}

usage_rows() {
  echo "SELECT customer_id, JSONExtractRaw(properties, '$DIMENSION_PROPERTY') AS dimension, toDecimal256(JSONExtractRaw(properties, '$3'), 30) AS value
        FROM $1 FINAL WHERE $scope AND type = '$2' AND $month$4"
}

lookup() {
  echo "SELECT DISTINCT organization_id, environment_scope_id, transaction_id FROM $1
        WHERE (organization_id, environment_scope_id, transaction_id) IN (SELECT toUUID('$organization'), toUUID('$environment_scope'), arrayJoin($2))"
}

query_of() {
  local grouping="GROUP BY GROUPING SETS ((customer_id, dimension), (customer_id))"
  case "$2" in
    한달사용량) echo "SELECT customer_id, dimension, sum(value) FROM ($(usage_rows "$1" "$COMMON_TYPE" "$SUMMED_PROPERTY" "")) $grouping" ;;
    한고객사용량) echo "SELECT customer_id, dimension, sum(value) FROM ($(usage_rows "$1" "$COMMON_TYPE" "$SUMMED_PROPERTY" " AND customer_id = '$one_customer'")) $grouping" ;;
    드문종류사용량) echo "SELECT customer_id, dimension, sum(value) FROM ($(usage_rows "$1" "$RARE_TYPE" "$RARE_TYPE_PROPERTY" "")) $grouping" ;;
    있는키찾기) lookup "$1" "$stored_keys" ;;
    없는키찾기) lookup "$1" "$absent_keys" ;;
  esac
}

answer_of() {
  clickhouse "SELECT count(), sum(cityHash64(*)) FROM ($(query_of "$1" "$2"))" | tr '\t' ' '
}

measure() {
  local comment="$run_tag-$1-$2"
  for _ in $(seq "$RUNS_PER_QUERY"); do
    clickhouse "$(query_of "$1" "$2") FORMAT Null SETTINGS log_comment = '$comment', $STEADY_THREADS"
  done
  clickhouse "SYSTEM FLUSH LOGS"
  clickhouse "SELECT concat('중앙값 ', toString(quantileExact(0.5)(query_duration_ms)), 'ms, 최소 ', toString(min(query_duration_ms)), 'ms, 읽은 행 ', toString(any(read_rows)), ', 메모리 ', toString(round(max(memory_usage) / 1048576)), 'MiB')
              FROM system.query_log WHERE type = 'QueryFinish' AND log_comment = '$comment'"
}

size_of() {
  clickhouse "SELECT concat('행 ', toString(sum(rows)), ', 파트 ', toString(count()), ', 크기 ', formatReadableSize(sum(bytes_on_disk)), ', 그 가운데 건너뛰기 인덱스 ', formatReadableSize(sum(secondary_indices_compressed_bytes)))
              FROM system.parts WHERE active AND database = '${1%%.*}' AND table = '${1#*.}'"
}

report_table() {
  local query
  echo "== ${1#*.}: $(size_of "$1")"
  for query in $QUERIES; do
    echo "$query: 답 $(answer_of "$1" "$query"), $(measure "$1" "$query")"
  done
}

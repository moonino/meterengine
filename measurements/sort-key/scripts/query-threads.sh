#!/usr/bin/env bash
# 앱의 계정으로 같은 사용량 조회를 여러 번 보내 조회마다 쓴 스레드 수와 걸린 시간을 낸다.
# 인수가 없으면 서버의 설정대로, 인수(바이트)를 주면 그 조회에만 스레드를 줄이는 기준을 그 값으로 바꿔 보낸다.
set -euo pipefail

REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
RUNS=20
SUMMED_PROPERTY=input_tokens
# event.sql의 decimal_properties가 약속하는 소수 자릿수다.
DECIMAL_SCALE=30
THREAD_FLOOR_SETTING=max_threads_min_free_memory_per_thread
THREAD_FLOOR_OVERRIDE="${1:-}"

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/measurements/dual-write/scripts/stores.sh"

app_user=$(kubectl -n "$NAMESPACE" get secret clickhouse -o jsonpath='{.data.username}' | base64 -d)
app_password=$(kubectl -n "$NAMESPACE" get secret clickhouse -o jsonpath='{.data.password}' | base64 -d)

# 프로파일은 계정마다 붙는다. 앱이 보내는 조회와 같은 설정을 받으려고 앱의 계정으로 보낸다.
clickhouse_as_app() {
  kubectl -n "$NAMESPACE" exec "$CLICKHOUSE_POD" -c clickhouse -- clickhouse-client \
    --user "$app_user" --password "$app_password" --database "$CLICKHOUSE_DATABASE" -q "$1"
}

run_tag="query-threads-$(date +%Y%m%d%H%M%S)"
settings="log_comment = '$run_tag'"
if [ -n "$THREAD_FLOOR_OVERRIDE" ]; then
  settings="$settings, $THREAD_FLOOR_SETTING = $THREAD_FLOOR_OVERRIDE"
fi

echo "서버의 기준: $(clickhouse_as_app "SELECT formatReadableSize(toUInt64(value)) FROM system.settings WHERE name = '$THREAD_FLOOR_SETTING'"), 이 실행의 기준: ${THREAD_FLOOR_OVERRIDE:-서버의 설정대로}"
echo "추적 메모리(시작): $(clickhouse "SELECT formatReadableSize(value) FROM system.metrics WHERE metric = 'MemoryTracking'")"
for _ in $(seq "$RUNS"); do
  clickhouse_as_app "SELECT customer_id, sum(toDecimal256OrNull(property_texts['$SUMMED_PROPERTY'], $DECIMAL_SCALE))
                     FROM event FINAL GROUP BY customer_id FORMAT Null SETTINGS $settings"
done
clickhouse "SYSTEM FLUSH LOGS"
# 조회 하나는 조회 스레드 밖에도 스레드를 쓴다. 이 조회는 조회 스레드가 2개면 가장 많을 때 4개, 1개로 줄면 2개를 쓴다.
clickhouse "SELECT concat('가장 많을 때의 스레드 ', toString(peak_threads_usage), '개: ', toString(count()), '번, 중앙값 ',
                          toString(quantileExact(0.5)(query_duration_ms)), 'ms, 범위 ', toString(min(query_duration_ms)), '~', toString(max(query_duration_ms)), 'ms')
            FROM system.query_log WHERE type = 'QueryFinish' AND log_comment = '$run_tag'
            GROUP BY peak_threads_usage ORDER BY peak_threads_usage"
echo "전체 중앙값: $(clickhouse "SELECT quantileExact(0.5)(query_duration_ms) FROM system.query_log WHERE type = 'QueryFinish' AND log_comment = '$run_tag'")ms"

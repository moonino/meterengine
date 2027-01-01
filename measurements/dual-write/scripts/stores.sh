# 두 저장소와 전환 단계를 다루는 함수. 이 폴더의 측정 스크립트가 source로 읽는다. env.sh를 먼저 읽어야 한다.
STAGE_METRIC=meterengine_event_store_stage
STAGE_TIMEOUT_SECONDS=60
# PostgreSQL에 이벤트를 쓰지 않는 단계다.
CLICKHOUSE_ONLY_STAGE=4
CLICKHOUSE_POD=chi-meterengine-events-0-0-0
# 복사본을 볼 때는 두 이름을 바꿔 준다(measurements/backfill/README.md).
POSTGRES_DATABASE="${POSTGRES_DATABASE:-meterengine}"
CLICKHOUSE_DATABASE="${CLICKHOUSE_DATABASE:-default}"

postgres() {
  kubectl -n "$NAMESPACE" exec postgres-0 -- psql -U meterengine -d "$POSTGRES_DATABASE" -Atc "$1"
}

clickhouse() {
  kubectl -n "$NAMESPACE" exec "$CLICKHOUSE_POD" -c clickhouse -- clickhouse-client --database "$CLICKHOUSE_DATABASE" -q "$1"
}

backend_pods() {
  kubectl -n "$NAMESPACE" get pods -l app.kubernetes.io/name=meterengine \
    -o jsonpath='{range .items[?(@.status.phase=="Running")]}{.metadata.name}{"\n"}{end}'
}

metrics_of() {
  kubectl get --raw "/api/v1/namespaces/$NAMESPACE/pods/$1:8080/proxy/actuator/prometheus" 2>/dev/null
}

# grep -q로 찾으면 찾자마자 읽기를 멈춰 kubectl이 끊기고 pipefail이 실패로 본다. 끝까지 읽는 awk로 값을 꺼낸다.
stage_read_by() {
  metrics_of "$1" | awk -v metric="$STAGE_METRIC" '$1 == metric {print int($2)}'
}

every_pod_reads() {
  local pod
  for pod in $(backend_pods); do
    [ "$(stage_read_by "$pod")" = "$1" ] || return 1
  done
}

wait_until_every_pod_reads() {
  local waited=0
  until every_pod_reads "$1"; do
    if [ "$waited" -ge "$STAGE_TIMEOUT_SECONDS" ]; then
      echo "${STAGE_TIMEOUT_SECONDS}초가 지나도 단계 $1을 읽지 않은 파드가 있다" >&2
      exit 1
    fi
    sleep 1
    waited=$((waited + 1))
  done
}

# 이미 쌓인 이벤트를 옮긴 뒤에 이중 쓰기를 끄면 그 뒤에 받는 이벤트가 ClickHouse에서 빠진다.
refuse_turning_dual_write_off_after_backfill() {
  if [ "$1" = 0 ] && [ "$(postgres 'SELECT count(*) FROM event_backfill')" != 0 ]; then
    echo "이미 쌓인 이벤트를 옮긴 뒤라 단계를 0으로 돌리지 않는다(measurements/backfill/README.md)" >&2
    exit 1
  fi
}

# 바꾼 시각을 DB의 시계로 돌려준다. event의 received_at과 같은 시계라 그대로 견줄 수 있다.
change_stage() {
  refuse_turning_dual_write_off_after_backfill "$1"
  postgres "UPDATE event_store_transition SET stage = $1, changed_at = now() RETURNING changed_at" | head -1
}

# 컨슈머 파드들의 지표에서 이름과 result가 맞는 줄의 값을 더한다. 그 지표가 없는 판이면 0이다.
consumer_count() {
  local consumer
  for consumer in $(backend_pods | grep '^consumer-'); do
    metrics_of "$consumer"
  done | awk -v name="$1{" -v result="result=\"$2\"" 'index($1, name) == 1 && index($1, result) > 0 { sum += $2 } END { printf "%d", sum }'
}

consumer_storage_delay() {
  local consumer
  consumer=$(backend_pods | grep '^consumer-')
  metrics_of "$consumer" | awk '
    /^meterengine_event_storage_delay_seconds_sum/ {sum = $2}
    /^meterengine_event_storage_delay_seconds_count/ {count = $2}
    END {print sum, count}'
}

mean_delay_between() {
  echo "$1 $2" | awk '{ stored = $4 - $2; if (stored > 0) printf "%.0fms (%d건)", ($3 - $1) / stored * 1000, stored; else printf "저장 0건" }'
}

current_stage() {
  postgres 'SELECT stage FROM event_store_transition'
}

# 단계 4부터 PostgreSQL의 건수는 늘지 않는다. 쓰고 있는 저장소의 건수를 본다.
stored_count() {
  if [ "$(current_stage)" = "$CLICKHOUSE_ONLY_STAGE" ]; then
    clickhouse 'SELECT count() FROM event'
  else
    postgres 'SELECT count(*) FROM event'
  fi
}

wait_until_stored() {
  local before=-1 now
  now=$(stored_count)
  until [ "$now" = "$before" ]; do
    sleep 5
    before=$now
    now=$(stored_count)
  done
}

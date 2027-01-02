# 복구 시험의 환경을 만들고 지우는 함수. env.sh 뒤에 source로 읽는다.
DRILL=recovery-drill
DRILL_DATABASE=recovery_drill
DRILL_TOPIC=recovery-drill.ingest
DRILL_DEAD_LETTER_TOPIC=recovery-drill.dlq
DRILL_REDIS_DATABASE=1
DRILL_PORT=18090
BASE_URL="http://localhost:$DRILL_PORT"
API_KEY="${API_KEY:-me_test_wiCp766QYNqhyYm4Z7Xq9wYosNvQCeVC}"
CLICKHOUSE_POD=chi-meterengine-events-0-0-0
CLICKHOUSE_ONLY_STAGE=4
WAIT_SECONDS=120

k() { kubectl -n "$NAMESPACE" "$@"; }
postgres_in() { k exec postgres-0 -- psql -U meterengine -d "$1" -v ON_ERROR_STOP=1 -qAtc "$2"; }
clickhouse() { k exec -i "$CLICKHOUSE_POD" -c clickhouse -- clickhouse-client --multiquery; }
drill_redis() { k exec redis-0 -c redis -- redis-cli -n "$DRILL_REDIS_DATABASE" "$@"; }
kafka_tool() { k exec kafka-0 -- "/opt/kafka/bin/$1" --bootstrap-server localhost:9092 "${@:2}"; }

# 저장된 이벤트의 건수. 표가 없으면 0이다.
stored_count() {
  echo "SELECT count() FROM $DRILL_DATABASE.event FINAL" | clickhouse
}
# 컨슈머가 아직 읽지 않은 이벤트 수. 한 번도 읽지 않은 파티션은 책갈피가 없어(-) 쌓인 것을 모두 센다.
unread_count() {
  kafka_tool kafka-consumer-groups.sh --group "$DRILL" --describe 2>/dev/null \
    | awk -v topic="$DRILL_TOPIC" '$2 == topic { lag += ($6 == "-" ? $5 : $6); seen = 1 } END { print seen ? lag : "unknown" }'
}

wait_until() {
  local waited=0 what="$1"
  shift
  until "$@"; do
    if [ "$waited" -ge "$WAIT_SECONDS" ]; then
      echo "${WAIT_SECONDS}초가 지나도 되지 않았다: $what" >&2
      exit 1
    fi
    sleep 1
    waited=$((waited + 1))
  done
}
has_stored() { [ "$(stored_count)" = "$1" ]; }
has_read_everything() { [ "$(unread_count)" = 0 ]; }
answers() { curl -fs -o /dev/null "$BASE_URL/actuator/health/readiness"; }
has_no_server() { [ -z "$(k get pods -l "app.kubernetes.io/name=$DRILL" -o name)" ]; }

close_port() {
  if [ -n "${port_forward:-}" ]; then
    kill "$port_forward" 2>/dev/null || true
    wait "$port_forward" 2>/dev/null || true
    port_forward=""
  fi
}
start_server() {
  k scale "deployment/$DRILL" --replicas=1 >/dev/null
  k rollout status "deployment/$DRILL" --timeout="${WAIT_SECONDS}s" >/dev/null
  k port-forward "deployment/$DRILL" "$DRILL_PORT:8080" >/dev/null 2>&1 &
  port_forward=$!
  wait_until "서버의 응답" answers
}
stop_server() {
  close_port
  k scale "deployment/$DRILL" --replicas=0 >/dev/null
  wait_until "서버 종료" has_no_server
}

delete_environment() {
  close_port
  k delete deployment "$DRILL" --ignore-not-found --wait=true >/dev/null
  wait_until "서버 종료" has_no_server
  kafka_tool kafka-consumer-groups.sh --delete --group "$DRILL" >/dev/null 2>&1 || true
  kafka_tool kafka-topics.sh --delete --if-exists --topic "$DRILL_TOPIC" >/dev/null 2>&1 || true
  kafka_tool kafka-topics.sh --delete --if-exists --topic "$DRILL_DEAD_LETTER_TOPIC" >/dev/null 2>&1 || true
  drill_redis flushdb >/dev/null
  echo "DROP DATABASE IF EXISTS $DRILL_DATABASE SYNC" | clickhouse
  postgres_in postgres "DROP DATABASE IF EXISTS $DRILL_DATABASE WITH (FORCE)" >/dev/null 2>&1
}
create_environment() {
  local image
  image="$(k get deployment/api -o jsonpath='{.spec.template.spec.containers[0].image}')"
  postgres_in postgres "CREATE DATABASE $DRILL_DATABASE"
  { echo "CREATE DATABASE $DRILL_DATABASE; USE $DRILL_DATABASE;"; cat "$REPOSITORY/backend/src/main/resources/clickhouse/event.sql"; } | clickhouse
  sed "s|image: IMAGE|image: $image|" "$REPOSITORY/measurements/recovery-drill/kubernetes/server.yaml" | kubectl apply -f - >/dev/null
  start_server
  postgres_in "$DRILL_DATABASE" "UPDATE event_store_transition SET stage = $CLICKHOUSE_ONLY_STAGE, changed_at = now()"
  # 서버는 단계를 5초마다 읽는다
  sleep 7
}

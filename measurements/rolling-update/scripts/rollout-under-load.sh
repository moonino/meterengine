#!/usr/bin/env bash
# 상시 부하를 거는 동안 api와 ingest 파드를 전부 새로 갈아 끼우고, 그동안 실패한 요청을 센다.
set -euo pipefail

if [ "$#" -lt 1 ]; then
  echo "사용법: $0 <실행 이름> [차트에 줄 --set 값 ...]" >&2
  exit 1
fi
RUN_ID="$1"
shift
CHART_SETTINGS=("$@")
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
LOAD_SECONDS=120
# 교체 전의 평상시 구간을 결과에 남기려고 부하를 먼저 걸고 기다린다.
SECONDS_BEFORE_ROLLOUT=20
ROLLOUT_TIMEOUT=90s

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"
source "$REPOSITORY/deploy/kubernetes/scripts/argocd-sync.sh"
# 재는 동안 helm으로 바꾼 값을 Argo CD가 되돌리지 않게 한다. 끝나면 다시 켜서 Git의 내용으로 돌아간다.
pause_automatic_sync
DEPLOYED_IMAGE_VALUES="$(deployed_image_values)"

# Argo CD는 Git의 정의에 없는 값(교체를 일으키려고 붙인 rolloutId)을 지우지 않는다. 준 값을 걷어 내고 다시 맡긴다.
restore_git_state() {
  helm_upgrade --reset-values || echo "재려고 준 값을 걷어 내지 못했다" >&2
  resume_automatic_sync
}
trap restore_git_state EXIT

helm_upgrade() {
  helm upgrade meterengine "$REPOSITORY/deploy/kubernetes/chart" -n "$NAMESPACE" --set-string "$DEPLOYED_IMAGE_VALUES" "$@" >/dev/null
}

wait_for_rollout() {
  for role in api ingest consumer; do
    kubectl -n "$NAMESPACE" rollout status "deployment/$role" --timeout="$ROLLOUT_TIMEOUT" >/dev/null
  done
}

every_application_answers() {
  local pod
  for pod in $(kubectl -n "$NAMESPACE" get pods -l app.kubernetes.io/name=meterengine -o jsonpath='{.items[*].metadata.name}'); do
    kubectl get --raw "/api/v1/namespaces/$NAMESPACE/pods/$pod:8080/proxy/actuator/health/readiness" >/dev/null 2>&1 || return 1
  done
}

# 프로브를 끈 설정에서는 Kubernetes가 앱이 뜨기 전에 준비됐다고 본다. 앱이 실제로 답하는지 직접 묻는다.
wait_for_applications() {
  until every_application_answers; do
    sleep 2
  done
}

# 재려는 설정을 먼저 깔아 둔다. 교체 중에 나가는 옛 파드도 그 설정을 따라야 하기 때문이다.
helm_upgrade ${CHART_SETTINGS[@]+"${CHART_SETTINGS[@]}"} --set rolloutId="$RUN_ID-before"
wait_for_rollout
wait_for_applications

BASE_URL="${BASE_URL:-http://localhost:28080}" \
  "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2>/dev/null &
load=$!

sleep "$SECONDS_BEFORE_ROLLOUT"
started=$(date +%s)
helm_upgrade ${CHART_SETTINGS[@]+"${CHART_SETTINGS[@]}"} --set rolloutId="$RUN_ID-after"
wait_for_rollout || echo "교체가 $ROLLOUT_TIMEOUT 안에 끝나지 않았다" >&2
echo "교체에 걸린 시간 $(( $(date +%s) - started ))초 (부하 시작 뒤 ${SECONDS_BEFORE_ROLLOUT}초에 시작)"
wait "$load"

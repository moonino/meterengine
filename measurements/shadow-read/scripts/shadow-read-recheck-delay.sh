#!/usr/bin/env bash
# api 서버가 처음 다른 것을 다시 견주기까지 두는 시간을 바꿔 놓고 부하 중에 견준 결과를 낸다. 끝나면 차트의 값으로 돌려 둔다.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <부하를 걸 시간(초)> <다시 견주기까지의 시간(예: 0s)>" >&2
  exit 1
fi
LOAD_SECONDS="$1"
RECHECK_DELAY="$2"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
RECHECK_DELAY_SETTING=METRIC_SHADOW_READ_RECHECK_DELAY
ROLLOUT_TIMEOUT=300s

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"

# 값을 지우면 서버는 application.properties의 기본값을 쓴다. 차트는 이 값을 주지 않는다.
restore_default_delay() {
  kubectl -n "$NAMESPACE" set env deploy/api "${RECHECK_DELAY_SETTING}-" > /dev/null
  wait_until_only_new_pods_remain
}

# 교체가 끝났다고 나와도 옛 파드는 내려가는 중일 수 있다. 그 파드가 세던 건수가 앞의 집계에만 들면 차이가 음수로 나온다.
wait_until_only_new_pods_remain() {
  kubectl -n "$NAMESPACE" rollout status deploy/api --timeout="$ROLLOUT_TIMEOUT" > /dev/null
  until [ "$(api_pod_count)" -eq "$(kubectl -n "$NAMESPACE" get deploy api -o jsonpath='{.spec.replicas}')" ]; do
    sleep 2
  done
}

api_pod_count() {
  kubectl -n "$NAMESPACE" get pods -l app.kubernetes.io/component=api --no-headers | wc -l
}
# 도중에 멈춰도 바꾼 값을 남기지 않는다.
trap restore_default_delay EXIT

kubectl -n "$NAMESPACE" set env deploy/api "${RECHECK_DELAY_SETTING}=${RECHECK_DELAY}" > /dev/null
wait_until_only_new_pods_remain
echo "다시 견주기까지 ${RECHECK_DELAY}"
"$REPOSITORY/measurements/shadow-read/scripts/shadow-read-under-load.sh" "$LOAD_SECONDS"

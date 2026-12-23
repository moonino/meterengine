#!/usr/bin/env bash
# 상시 부하를 거는 동안 Kafka 브로커 파드 하나를 강제로 죽이고, 그동안 실패한 요청을 센다.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <실행 이름> <죽일 브로커 파드>" >&2
  exit 1
fi
RUN_ID="$1"
BROKER_POD="$2"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
LOAD_SECONDS=120
# 죽이기 전의 평상시 구간을 결과에 남기려고 부하를 먼저 걸고 기다린다.
SECONDS_BEFORE_KILL=20
RECOVERY_TIMEOUT=180s

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"

BASE_URL="${BASE_URL:-http://localhost:28080}" \
  "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2>/dev/null &
load=$!

sleep "$SECONDS_BEFORE_KILL"
killed=$(date +%s)
# 종료 절차 없이 바로 없앤다. 서버가 갑자기 꺼진 경우를 흉내 낸다.
kubectl -n "$NAMESPACE" delete pod "$BROKER_POD" --grace-period=0 --force >/dev/null 2>&1
# 지운 직후에는 새 파드가 아직 없어 기다리기가 바로 실패한다. 생길 때까지 다시 묻는다.
until kubectl -n "$NAMESPACE" wait --for=condition=Ready "pod/$BROKER_POD" --timeout="$RECOVERY_TIMEOUT" >/dev/null 2>&1; do
  sleep 1
done
echo "$BROKER_POD 가 다시 준비되기까지 $(( $(date +%s) - killed ))초 (부하 시작 뒤 ${SECONDS_BEFORE_KILL}초에 죽임)"
wait "$load"

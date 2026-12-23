#!/usr/bin/env bash
# 정한 시간 동안 노드별 CPU와 메모리 사용량을 CSV로 적는다. 부하를 거는 동안 옆에서 돌린다.
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <적을 CSV 파일> <적을 시간(초)>" >&2
  exit 1
fi
OUTPUT="$1"
DURATION_SECONDS="$2"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
# metrics-server가 kubelet에서 값을 걷는 주기다. 더 자주 읽어도 같은 값이 나온다.
INTERVAL_SECONDS=15
NODE_ROLE_LABEL=meterengine/node

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"

# "노드 이름=역할;" 을 이어 붙인 한 줄. 역할 라벨이 없는 control-plane은 그 이름으로 적는다.
node_roles() {
  kubectl get nodes --no-headers -L "$NODE_ROLE_LABEL" | awk '{ printf "%s=%s;", $1, (NF >= 6 ? $6 : "control-plane") }'
}

# `kubectl top`의 "이름 250m 12% 1024Mi 28%" 줄을 "경과 초,이름,역할,CPU(m),메모리(Mi)"로 바꾼다.
usage_rows() {
  local elapsed="$1" roles="$2"
  kubectl top nodes --no-headers | awk -v elapsed="$elapsed" -v roles="$roles" '
    BEGIN { count = split(roles, pairs, ";"); for (i = 1; i < count; i++) { split(pairs[i], pair, "="); role[pair[1]] = pair[2] } }
    { sub(/m$/, "", $2); sub(/Mi$/, "", $4); print elapsed "," $1 "," role[$1] "," $2 "," $4 }'
}

roles="$(node_roles)"
echo "elapsed_seconds,node,role,cpu_millicores,memory_mi" > "$OUTPUT"
started=$(date +%s)
while elapsed=$(( $(date +%s) - started )); [ "$elapsed" -le "$DURATION_SECONDS" ]; do
  usage_rows "$elapsed" "$roles" >> "$OUTPUT"
  sleep "$INTERVAL_SECONDS"
done

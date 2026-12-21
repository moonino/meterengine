#!/usr/bin/env bash
# kind 클러스터를 만들고 worker를 역할마다 정한 크기의 서버처럼 자른다.
set -euo pipefail

source "$(dirname "$0")/env.sh"
# 역할, 대수, 메모리(Mi). 팀의 AWS 운영 인스턴스(t4g.medium, db.t4g.medium, kafka.t3.small)의 크기를 따른다.
NODE_GROUPS=(
  "app 2 4096"
  "db 1 4096"
  "kafka 3 2048"
  "clickhouse 1 4096"
  "ops 1 3072"
)
# 아무 파드나 받는 역할. 나머지 노드는 taint로 막아 제 역할의 파드만 받는다.
OPEN_ROLE=app
NODE_ROLE_KEY=meterengine/node
NODE_CPUS=2
# 노드의 메모리 가운데 kubelet과 컨테이너 실행기가 쓰는 몫. 파드는 나머지만 쓴다.
NODE_SYSTEM_MEMORY_MI=512

docker_cpus=$(docker info --format '{{.NCPU}}')
docker_memory_mi=$(( $(docker info --format '{{.MemTotal}}') / 1024 / 1024 ))

taint_of() {
  local role=$1
  if [ "$role" != "$OPEN_ROLE" ]; then
    echo "          taints: [{ key: $NODE_ROLE_KEY, value: $role, effect: NoSchedule }]"
  fi
}

# kubelet은 노드의 용량을 Docker 전체로 안다. 파드 몫을 뺀 나머지를 예약으로 돌려 파드 몫만 남긴다.
worker_of() {
  local role=$1 memory_mi=$2
  local reserved_cpus=$(( docker_cpus - NODE_CPUS ))
  local reserved_memory_mi=$(( docker_memory_mi - (memory_mi - NODE_SYSTEM_MEMORY_MI) ))
  cat <<WORKER
  - role: worker
    labels:
      $NODE_ROLE_KEY: $role
    kubeadmConfigPatches:
      - |
        kind: JoinConfiguration
        nodeRegistration:
          kubeletExtraArgs:
            system-reserved: "cpu=${reserved_cpus},memory=${reserved_memory_mi}Mi"
WORKER
  taint_of "$role"
}

workers() {
  local group role count memory_mi
  for group in "${NODE_GROUPS[@]}"; do
    read -r role count memory_mi <<<"$group"
    for _ in $(seq "$count"); do
      worker_of "$role" "$memory_mi"
    done
  done
}

# 예약은 파드의 메모리 합만 막고 CPU는 막지 못한다. 노드 컨테이너에 한도를 걸어 노드 전체를 막는다.
limit_nodes() {
  local group role memory_mi node
  for group in "${NODE_GROUPS[@]}"; do
    read -r role _ memory_mi <<<"$group"
    for node in $(kubectl get nodes -l "$NODE_ROLE_KEY=$role" -o jsonpath='{.items[*].metadata.name}'); do
      docker update --cpus "$NODE_CPUS" --memory "${memory_mi}m" --memory-swap "${memory_mi}m" "$node" >/dev/null
    done
  done
}

{ cat "$KUBERNETES_HOME/kind/cluster.yaml"; workers; } | kind create cluster --config - --kubeconfig "$KUBECONFIG"
limit_nodes

#!/usr/bin/env bash
# kind 클러스터를 만들고 worker를 정한 크기의 서버처럼 자른다.
set -euo pipefail

source "$(dirname "$0")/env.sh"
WORKER_COUNT=3
# worker 한 대의 크기. CPU는 팀의 AWS 앱 서버와 같고, 메모리는 4Gi짜리 저장소 하나와 backend 하나가 들어가는 크기다.
WORKER_CPUS=2
WORKER_MEMORY_MI=6144
# 노드의 메모리 가운데 kubelet과 컨테이너 실행기가 쓰는 몫. 파드는 나머지만 쓴다.
WORKER_SYSTEM_MEMORY_MI=512
# control-plane 노드와 Docker 자체가 쓸 몫
DOCKER_SPARE_MEMORY_MI=4096

docker_cpus=$(docker info --format '{{.NCPU}}')
docker_memory_mi=$(( $(docker info --format '{{.MemTotal}}') / 1024 / 1024 ))
needed_memory_mi=$(( WORKER_COUNT * WORKER_MEMORY_MI + DOCKER_SPARE_MEMORY_MI ))
if [ "$docker_memory_mi" -lt "$needed_memory_mi" ]; then
  echo "Docker 메모리가 모자란다: ${docker_memory_mi}Mi, 필요한 양 ${needed_memory_mi}Mi" >&2
  exit 1
fi

# kubelet은 노드의 용량을 Docker 전체로 안다. 파드 몫을 뺀 나머지를 예약으로 돌려 파드 몫만 남긴다.
reserved_cpus=$(( docker_cpus - WORKER_CPUS ))
reserved_memory_mi=$(( docker_memory_mi - (WORKER_MEMORY_MI - WORKER_SYSTEM_MEMORY_MI) ))
sed "s/SYSTEM_RESERVED/cpu=${reserved_cpus},memory=${reserved_memory_mi}Mi/" "$KUBERNETES_HOME/kind/cluster.yaml" \
  | kind create cluster --config - --kubeconfig "$KUBECONFIG"

# 예약은 파드의 메모리 합만 막고 CPU는 막지 못한다. 노드 컨테이너에 한도를 걸어 노드 전체를 막는다.
for worker in $(kind get nodes --name "$CLUSTER_NAME" | grep worker); do
  docker update --cpus "$WORKER_CPUS" --memory "${WORKER_MEMORY_MI}m" --memory-swap "${WORKER_MEMORY_MI}m" "$worker" >/dev/null
done

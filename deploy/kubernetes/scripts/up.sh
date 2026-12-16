#!/usr/bin/env bash
# kind 클러스터를 만들고 저장소를 띄운다. 이미 있는 것은 두고 빠진 것만 채운다.
set -euo pipefail

source "$(dirname "$0")/env.sh"
WAIT=300s

if ! kind get clusters | grep -qx "$CLUSTER_NAME"; then
  "$KUBERNETES_HOME/scripts/create-cluster.sh"
fi

kubectl apply -f "$KUBERNETES_HOME/infra/namespace.yaml"
kubectl apply -f "$KUBERNETES_HOME/infra/"
kubectl -n "$NAMESPACE" rollout status statefulset/postgres --timeout="$WAIT"
kubectl -n "$NAMESPACE" rollout status statefulset/kafka --timeout="$WAIT"

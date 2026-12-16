#!/usr/bin/env bash
# kind 클러스터를 만든다. 이미 있으면 그대로 둔다.
set -euo pipefail

source "$(dirname "$0")/env.sh"

if ! kind get clusters | grep -qx "$CLUSTER_NAME"; then
  "$KUBERNETES_HOME/scripts/create-cluster.sh"
fi

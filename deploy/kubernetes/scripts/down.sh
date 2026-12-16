#!/usr/bin/env bash
# 클러스터를 통째로 지운다. 안에 든 데이터도 함께 사라진다.
set -euo pipefail

source "$(dirname "$0")/env.sh"
kind delete cluster --name "$CLUSTER_NAME" --kubeconfig "$KUBECONFIG"

#!/usr/bin/env bash
# Argo CD에 backend를 맡긴다. 이미지 주소의 계정 번호는 커밋되지 않는 work/aws/account-id에서 읽어 채운다.
set -euo pipefail

source "$(dirname "$0")/env.sh"
account_id="$(cat "$KUBERNETES_HOME/../../work/aws/account-id")"
sed "s/value: ACCOUNT_ID\./value: $account_id./" "$KUBERNETES_HOME/ops/argocd-application.yaml" | kubectl apply -f - "$@"

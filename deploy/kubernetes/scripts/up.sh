#!/usr/bin/env bash
# kind 클러스터와 Argo CD를 띄우고, 나머지(운영 도구, 저장소, 앱)는 Argo CD가 Git을 읽어 올리게 한다. 이미 있는 것은 두고 빠진 것만 채운다.
set -euo pipefail

source "$(dirname "$0")/env.sh"
GATEWAY_API_VERSION=v1.7.0
ARGOCD_CHART_VERSION=10.20.13
CLICKHOUSE_POD=chi-meterengine-events-0-0-0
WAIT=300s

if ! kind get clusters | grep -qx "$CLUSTER_NAME"; then
  "$KUBERNETES_HOME/scripts/create-cluster.sh"
fi

kubectl apply -f "$KUBERNETES_HOME/infra/namespace.yaml"
# 백업과 이미지 받기에 쓰는 AWS 키. deploy/aws/issue-keys.sh로 먼저 만들어 둔다
"$KUBERNETES_HOME/scripts/load-aws-secrets.sh"
# Traefik 3.8은 Gateway API 1.7 이상의 CRD를 요구한다. Traefik의 CRD 차트는 더 낮은 판을 담고 있어 원본을 쓴다.
kubectl apply --server-side -f \
  "https://github.com/kubernetes-sigs/gateway-api/releases/download/$GATEWAY_API_VERSION/standard-install.yaml"
helm upgrade --install argocd argo-cd --repo https://argoproj.github.io/argo-helm --version "$ARGOCD_CHART_VERSION" \
  -n argocd --create-namespace -f "$KUBERNETES_HOME/ops/argocd-values.yaml" --wait --timeout "$WAIT"

# 저장소의 ClickHouse와 Redis는 운영 도구가 넣는 CRD가 있어야 적용된다. 운영 도구를 먼저 올린다.
kubectl apply -f "$KUBERNETES_HOME/ops/tools-application.yaml"
kubectl -n argocd wait application/cluster-tools --for=jsonpath='{.status.sync.status}'=Synced --timeout="$WAIT"
kubectl -n argocd wait application/cluster-tools --for=jsonpath='{.status.health.status}'=Healthy --timeout="$WAIT"
kubectl apply -f "$KUBERNETES_HOME/ops/storage-application.yaml"
# 저장소는 자동으로 맞추지 않는다. 화면에서 Sync를 누르는 것과 같은 요청을 한 번 보낸다.
kubectl -n argocd patch application meterengine-storage --type merge \
  -p '{"operation":{"sync":{"syncOptions":["ServerSideApply=true"]}}}'
kubectl -n argocd wait application/meterengine-storage --for=jsonpath='{.status.sync.status}'=Synced --timeout="$WAIT"
kubectl -n "$NAMESPACE" rollout status statefulset/postgres --timeout="$WAIT"
kubectl -n "$NAMESPACE" rollout status statefulset/kafka --timeout="$WAIT"
kubectl -n "$NAMESPACE" wait clickhouseinstallation/meterengine --for=jsonpath='{.status.status}'=Completed --timeout="$WAIT"
kubectl -n "$NAMESPACE" exec -i "$CLICKHOUSE_POD" -c clickhouse -- clickhouse-client --multiquery \
  < "$KUBERNETES_HOME/../../backend/src/main/resources/clickhouse/event.sql"

# 첫 토큰은 예약된 때를 기다리지 않고 바로 받는다. 없으면 backend의 이미지를 받지 못한다.
token_job="image-pull-token-$(date +%s)"
kubectl -n "$NAMESPACE" create job --from=cronjob/image-pull-token "$token_job"
kubectl -n "$NAMESPACE" wait "job/$token_job" --for=condition=complete --timeout="$WAIT"
# backend는 helm으로 직접 올리지 않는다. Argo CD가 Git의 차트와 값을 읽어 올리고 그 상태로 유지한다.
"$KUBERNETES_HOME/scripts/apply-application.sh"
kubectl -n argocd wait application/meterengine --for=jsonpath='{.status.sync.status}'=Synced --timeout="$WAIT"
for role in api ingest consumer; do
  kubectl -n "$NAMESPACE" rollout status "deployment/$role" --timeout="$WAIT"
done
echo "입구 주소 http://localhost:28080"

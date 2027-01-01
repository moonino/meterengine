#!/usr/bin/env bash
# kind 클러스터를 만들고 저장소, 입구, 사용량 수집기, 앱을 차례로 띄운다. 이미 있는 것은 두고 빠진 것만 채운다.
set -euo pipefail

source "$(dirname "$0")/env.sh"
GATEWAY_API_VERSION=v1.7.0
TRAEFIK_CHART_VERSION=43.3.0
METRICS_SERVER_CHART_VERSION=3.14.0
ARGOCD_CHART_VERSION=10.20.13
PROMETHEUS_STACK_CHART_VERSION=96.9.4
CLICKHOUSE_OPERATOR_CHART_VERSION=0.28.0
REDIS_OPERATOR_CHART_VERSION=0.28.1
CLICKHOUSE_POD=chi-meterengine-events-0-0-0
# backend를 어떤 판으로 몇 대 띄울지 적은 배포 구성 저장소의 값 파일. Argo CD가 읽는 것과 같은 파일이다.
DEPLOY_VALUES_URL=https://raw.githubusercontent.com/moonino/meterengine-deploy/main/meterengine/values.yaml
WAIT=300s

if ! kind get clusters | grep -qx "$CLUSTER_NAME"; then
  "$KUBERNETES_HOME/scripts/create-cluster.sh"
fi

kubectl apply -f "$KUBERNETES_HOME/infra/namespace.yaml"
# 백업과 이미지 받기에 쓰는 AWS 키. deploy/aws/issue-keys.sh로 먼저 만들어 둔다
"$KUBERNETES_HOME/scripts/load-aws-secrets.sh"
# infra의 ClickHouseInstallation은 이 운영 도구가 넣는 CRD가 있어야 적용된다
helm upgrade --install clickhouse-operator altinity-clickhouse-operator --repo https://helm.altinity.com \
  --version "$CLICKHOUSE_OPERATOR_CHART_VERSION" -n clickhouse-operator --create-namespace \
  -f "$KUBERNETES_HOME/ops/clickhouse-operator-values.yaml" --wait --timeout "$WAIT"
# infra의 Redis도 이 운영 도구가 넣는 CRD가 있어야 적용된다
helm upgrade --install redis-operator redis-operator --repo https://ot-container-kit.github.io/helm-charts \
  --version "$REDIS_OPERATOR_CHART_VERSION" -n redis-operator --create-namespace \
  -f "$KUBERNETES_HOME/ops/redis-operator-values.yaml" --wait --timeout "$WAIT"
kubectl apply -f "$KUBERNETES_HOME/infra/"
kubectl -n "$NAMESPACE" rollout status statefulset/postgres --timeout="$WAIT"
kubectl -n "$NAMESPACE" rollout status statefulset/kafka --timeout="$WAIT"
kubectl -n "$NAMESPACE" wait clickhouseinstallation/meterengine --for=jsonpath='{.status.status}'=Completed --timeout="$WAIT"
kubectl -n "$NAMESPACE" exec -i "$CLICKHOUSE_POD" -c clickhouse -- clickhouse-client --multiquery \
  < "$KUBERNETES_HOME/../../backend/src/main/resources/clickhouse/event.sql"

# Traefik 3.8은 Gateway API 1.7 이상의 CRD를 요구한다. Traefik의 CRD 차트는 더 낮은 판을 담고 있어 원본을 쓴다.
kubectl apply --server-side -f \
  "https://github.com/kubernetes-sigs/gateway-api/releases/download/$GATEWAY_API_VERSION/standard-install.yaml"
helm upgrade --install traefik traefik --repo https://traefik.github.io/charts --version "$TRAEFIK_CHART_VERSION" \
  -n traefik --create-namespace -f "$KUBERNETES_HOME/gateway/traefik-values.yaml" --wait --timeout "$WAIT"

helm upgrade --install metrics-server metrics-server --repo https://kubernetes-sigs.github.io/metrics-server/ \
  --version "$METRICS_SERVER_CHART_VERSION" -n kube-system \
  -f "$KUBERNETES_HOME/ops/metrics-server-values.yaml" --wait --timeout "$WAIT"
helm upgrade --install argocd argo-cd --repo https://argoproj.github.io/argo-helm --version "$ARGOCD_CHART_VERSION" \
  -n argocd --create-namespace -f "$KUBERNETES_HOME/ops/argocd-values.yaml" --wait --timeout "$WAIT"
helm upgrade --install prometheus kube-prometheus-stack --repo https://prometheus-community.github.io/helm-charts \
  --version "$PROMETHEUS_STACK_CHART_VERSION" -n monitoring --create-namespace \
  -f "$KUBERNETES_HOME/ops/prometheus-values.yaml" --wait --timeout "$WAIT"

# 이미지 저장소가 없다. Argo CD가 올릴 판의 이미지를 노드에 먼저 실어 둔다.
image_tag="$(curl -fsSL "$DEPLOY_VALUES_URL" | awk '/^  tag:/ {print $2}')"
"$KUBERNETES_HOME/scripts/build-image.sh" "$image_tag"
# backend는 helm으로 직접 올리지 않는다. Argo CD가 Git의 차트와 값을 읽어 올리고 그 상태로 유지한다.
kubectl apply -f "$KUBERNETES_HOME/ops/argocd-application.yaml"
kubectl -n argocd wait application/meterengine --for=jsonpath='{.status.sync.status}'=Synced --timeout="$WAIT"
for role in api ingest consumer; do
  kubectl -n "$NAMESPACE" rollout status "deployment/$role" --timeout="$WAIT"
done
echo "입구 주소 http://localhost:28080"

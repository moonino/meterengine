#!/usr/bin/env bash
# 상시 부하를 거는 동안 배포 구성 저장소의 이미지 태그를 바꿔 push하고, Argo CD가 파드를 갈아 끼우는 동안 실패한 요청을 센다.
# 올릴 커밋의 이미지가 ECR에 있어야 한다.
# 쓰는 법: gitops-rollout-under-load.sh <실행 이름> <올릴 커밋>
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "사용법: $0 <실행 이름> <올릴 커밋>" >&2
  exit 1
fi
RUN_ID="$1"
NEW_IMAGE_TAG="$2"
REPOSITORY="$(cd "$(dirname "$0")/../../.." && pwd)"
DEPLOY_REPOSITORY="${DEPLOY_REPOSITORY:-$REPOSITORY/../meterengine-deploy}"
VALUES_FILE=meterengine/values.yaml
LOAD_SECONDS=120
# 교체 전의 평상시 구간을 결과에 남기려고 부하를 먼저 걸고 기다린다.
SECONDS_BEFORE_ROLLOUT=20
ROLLOUT_TIMEOUT=90s

source "$REPOSITORY/deploy/kubernetes/scripts/env.sh"

# 저장소에 이미지가 없으면 새 파드가 뜨지 못하고 교체가 멈춘다.
require_image_in_registry() {
  if ! AWS_SHARED_CREDENTIALS_FILE="$REPOSITORY/work/aws/credentials" AWS_PAGER="" \
    aws --profile meterengine-ecr-admin --region ap-southeast-2 ecr describe-images \
    --repository-name meterengine-backend --image-ids imageTag="$NEW_IMAGE_TAG" >/dev/null; then
    echo "ECR에 ${NEW_IMAGE_TAG} 이미지가 없다" >&2
    exit 1
  fi
}

deployed_tag() {
  kubectl -n "$NAMESPACE" get "deployment/$1" -o jsonpath='{.spec.template.spec.containers[0].image}' | cut -d: -f2
}

push_new_image_tag() {
  sed -i.before "s/^  tag: .*/  tag: \"$NEW_IMAGE_TAG\"/" "$DEPLOY_REPOSITORY/$VALUES_FILE"
  rm "$DEPLOY_REPOSITORY/$VALUES_FILE.before"
  git -C "$DEPLOY_REPOSITORY" commit -q -m "chore: backend를 ${NEW_IMAGE_TAG}로 올린다" \
    ${COMMIT_FOOTER:+-m "$COMMIT_FOOTER"} -- "$VALUES_FILE"
  git -C "$DEPLOY_REPOSITORY" push -q origin HEAD
}

# Argo CD는 3분마다 Git을 본다. 재는 시간 안에 들어오게 바로 보라고 알린다.
ask_argocd_to_look_now() {
  kubectl -n argocd annotate application meterengine argocd.argoproj.io/refresh=normal --overwrite >/dev/null
}

wait_until_argocd_applies() {
  until [ "$(deployed_tag api)" = "$NEW_IMAGE_TAG" ]; do
    sleep 1
  done
}

wait_for_rollout() {
  local role
  for role in api ingest consumer; do
    kubectl -n "$NAMESPACE" rollout status "deployment/$role" --timeout="$ROLLOUT_TIMEOUT" >/dev/null
  done
}

if [ "$(deployed_tag api)" = "$NEW_IMAGE_TAG" ]; then
  echo "이미 ${NEW_IMAGE_TAG}가 떠 있다. 다른 커밋을 준다" >&2
  exit 1
fi
if [ -n "$(git -C "$DEPLOY_REPOSITORY" status --porcelain)" ]; then
  echo "배포 구성 저장소(${DEPLOY_REPOSITORY})에 커밋하지 않은 변경이 있다" >&2
  exit 1
fi
require_image_in_registry

BASE_URL="${BASE_URL:-http://localhost:28080}" \
  "$REPOSITORY/measurements/steady-load/scripts/steady-load.sh" "$RUN_ID" "$LOAD_SECONDS" 2>/dev/null &
load=$!

sleep "$SECONDS_BEFORE_ROLLOUT"
pushed=$(date +%s)
push_new_image_tag
ask_argocd_to_look_now
wait_until_argocd_applies
applied=$(date +%s)
wait_for_rollout || echo "교체가 $ROLLOUT_TIMEOUT 안에 끝나지 않았다" >&2
echo "push한 뒤 Argo CD가 적용하기까지 $((applied - pushed))초, 교체가 끝나기까지 $(( $(date +%s) - pushed ))초 (부하 시작 뒤 ${SECONDS_BEFORE_ROLLOUT}초에 push)"
wait "$load"

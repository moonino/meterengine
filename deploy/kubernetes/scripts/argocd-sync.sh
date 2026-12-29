#!/usr/bin/env bash
# Argo CD가 backend를 Git의 내용으로 맞추는 것을 잠깐 멈추고 다시 켠다. env.sh 뒤에 source로 불러 쓴다.
# helm upgrade로 값을 잠깐 바꾸는 측정 스크립트가 쓴다. 멈추지 않으면 바꾼 값을 Argo CD가 되돌린다.
ARGOCD_APPLICATION=meterengine
ARGOCD_APPLICATION_FILE="$KUBERNETES_HOME/ops/argocd-application.yaml"

pause_automatic_sync() {
  kubectl -n argocd patch application "$ARGOCD_APPLICATION" --type merge \
    -p '{"spec":{"syncPolicy":{"automated":null}}}' >/dev/null
}

# 차트의 기본 태그는 배포 구성 저장소에 적힌 판과 다를 수 있다. helm으로 올릴 때 이 값을 주어야 재는 동안 판이 바뀌지 않는다.
deployed_image_tag() {
  kubectl -n "$NAMESPACE" get deployment/api -o jsonpath='{.spec.template.spec.containers[0].image}' | cut -d: -f2
}

# 정의를 다시 적용해 자동 맞춤을 켠다. 켜면 Argo CD가 Git의 정의에 있는 값을 되돌린다. 정의에 없는 값은 지우지 않는다.
resume_automatic_sync() {
  kubectl apply -f "$ARGOCD_APPLICATION_FILE" >/dev/null
}

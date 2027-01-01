#!/usr/bin/env bash
# Argo CD가 backend를 Git의 내용으로 맞추는 것을 잠깐 멈추고 다시 켠다. env.sh 뒤에 source로 불러 쓴다.
# helm upgrade로 값을 잠깐 바꾸는 측정 스크립트가 쓴다. 멈추지 않으면 바꾼 값을 Argo CD가 되돌린다.
ARGOCD_APPLICATION=meterengine

pause_automatic_sync() {
  kubectl -n argocd patch application "$ARGOCD_APPLICATION" --type merge \
    -p '{"spec":{"syncPolicy":{"automated":null}}}' >/dev/null
}

# 차트의 기본 이미지는 지금 떠 있는 것과 다르다. helm으로 올릴 때 이 값을 --set-string으로 주어야 재는 동안 판이 바뀌지 않는다.
deployed_image_values() {
  local pod='{.spec.template.spec'
  kubectl -n "$NAMESPACE" get deployment/api -o jsonpath="$pod.containers[0].image} $pod.imagePullSecrets[0].name}" \
    | awk '{ split($1, image, ":"); printf "image.repository=%s,image.tag=%s,image.pullSecretName=%s", image[1], image[2], $2 }'
}

# 정의를 다시 적용해 자동 맞춤을 켠다. 켜면 Argo CD가 Git의 정의에 있는 값을 되돌린다. 정의에 없는 값은 지우지 않는다.
resume_automatic_sync() {
  "$KUBERNETES_HOME/scripts/apply-application.sh" >/dev/null
}

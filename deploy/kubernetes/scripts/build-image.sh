#!/usr/bin/env bash
# 차트의 image.tag가 가리키는 커밋의 backend를 이미지로 만들어 클러스터 노드에 싣는다.
set -euo pipefail

source "$(dirname "$0")/env.sh"
REPOSITORY="$(cd "$KUBERNETES_HOME/../.." && pwd)"
IMAGE_TAG="$(awk '/^  tag:/ {print $2}' "$KUBERNETES_HOME/chart/values.yaml")"
IMAGE="meterengine-backend:$IMAGE_TAG"

# 작업 중인 파일이 아니라 태그가 가리키는 커밋의 내용으로 만든다. 태그와 이미지 내용이 어긋나지 않게 한다.
git -C "$REPOSITORY" archive --format=tar "$IMAGE_TAG:backend" | docker build -t "$IMAGE" -
kind load docker-image "$IMAGE" --name "$CLUSTER_NAME"

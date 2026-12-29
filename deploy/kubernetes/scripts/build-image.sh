#!/usr/bin/env bash
# 주어진 커밋의 backend를 이미지로 만들어 클러스터 노드에 싣는다. 이미지 저장소가 없어 Argo CD가 올리기 전에 실어 둔다.
# 쓰는 법: build-image.sh <커밋>
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "사용법: $0 <커밋>" >&2
  exit 1
fi

source "$(dirname "$0")/env.sh"
REPOSITORY="$(cd "$KUBERNETES_HOME/../.." && pwd)"
IMAGE_TAG="$1"
IMAGE="meterengine-backend:$IMAGE_TAG"

# 작업 중인 파일이 아니라 그 커밋의 내용으로 만든다. 태그와 이미지 내용이 어긋나지 않게 한다.
git -C "$REPOSITORY" archive --format=tar "$IMAGE_TAG:backend" | docker build -t "$IMAGE" -
kind load docker-image "$IMAGE" --name "$CLUSTER_NAME"

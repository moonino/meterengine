#!/usr/bin/env bash
# 파라미터 스토어의 키를 클러스터의 Secret에 넣는다. 파라미터 스토어 담당자의 키(work/aws/credentials)로 읽는다.
# 키는 deploy/aws/issue-keys.sh가 만든다.
set -euo pipefail

source "$(dirname "$0")/env.sh"
ACCOUNT_ID="$(cat "$KUBERNETES_HOME/../../work/aws/account-id")"
export AWS_SHARED_CREDENTIALS_FILE="$KUBERNETES_HOME/../../work/aws/credentials"
export AWS_PROFILE=meterengine-parameter-store-admin AWS_REGION=ap-southeast-2 AWS_PAGER=""

parameter() {
  aws ssm get-parameter --name "/meterengine/$1" --with-decryption --query Parameter.Value --output text
}
# 값을 명령 인자로 주면 프로세스 목록에 보인다. 표준 입력으로 넘긴다.
put_secret() {
  kubectl -n "$NAMESPACE" apply -f -
}

backup_key_id="$(parameter clickhouse-backup/access-key-id)"
backup_secret="$(parameter clickhouse-backup/secret-access-key)"
pull_key_id="$(parameter image-pull/access-key-id)"
pull_secret="$(parameter image-pull/secret-access-key)"
put_secret <<YAML
apiVersion: v1
kind: Secret
metadata:
  name: clickhouse-backup
stringData:
  BACKUP_URL: https://meterengine-backup-$ACCOUNT_ID.s3.$AWS_REGION.amazonaws.com/clickhouse
  AWS_ACCESS_KEY_ID: $backup_key_id
  AWS_SECRET_ACCESS_KEY: $backup_secret
---
apiVersion: v1
kind: Secret
metadata:
  name: image-pull-aws
stringData:
  REGISTRY: $ACCOUNT_ID.dkr.ecr.$AWS_REGION.amazonaws.com
  AWS_REGION: $AWS_REGION
  AWS_ACCESS_KEY_ID: $pull_key_id
  AWS_SECRET_ACCESS_KEY: $pull_secret
YAML

# 토큰은 infra/image-pull-token.yaml의 작업이 채운다. 이미 있으면 지금 토큰을 지우지 않는다.
if ! kubectl -n "$NAMESPACE" get secret ecr-pull >/dev/null 2>&1; then
  kubectl -n "$NAMESPACE" create secret generic ecr-pull --type=kubernetes.io/dockerconfigjson \
    --from-literal=.dockerconfigjson='{"auths":{}}'
fi

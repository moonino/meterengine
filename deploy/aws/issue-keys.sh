#!/usr/bin/env bash
# 액세스 키를 새로 만들어 둘 곳에 넣고 앞의 키를 지운다. 키 값은 화면에 찍지 않는다.
#   담당자 계정(사람이 쓴다): 커밋되지 않는 work/aws/credentials
#   기계 계정(클러스터가 쓴다): 파라미터 스토어에 암호화해서
# 먼저 Terraform을 적용하고 `aws login --profile meterengine --region ap-southeast-2`로 로그인해 둔다.
set -euo pipefail

export AWS_PROFILE=meterengine AWS_REGION=ap-southeast-2 AWS_PAGER=""
SERVICE_ADMINS=(s3-admin ecr-admin parameter-store-admin)
MACHINE_USERS=(clickhouse-backup image-pull)
REPOSITORY="$(cd "$(dirname "$0")/../.." && pwd)"
CREDENTIALS="$REPOSITORY/work/aws/credentials"
ACCOUNT_ID="$(cat "$REPOSITORY/work/aws/account-id")"

if [ "$(aws sts get-caller-identity --query Account --output text)" != "$ACCOUNT_ID" ]; then
  echo "로그인한 계정이 ${ACCOUNT_ID}가 아니다" >&2
  exit 1
fi
if ! git -C "$REPOSITORY" check-ignore -q "$CREDENTIALS"; then
  echo "${CREDENTIALS}가 커밋될 수 있다" >&2
  exit 1
fi

# "<키 번호> <비밀 값>"을 돌려준다
new_key() {
  aws iam create-access-key --user-name "$1" --query 'AccessKey.[AccessKeyId,SecretAccessKey]' --output text
}
key_ids() {
  aws iam list-access-keys --user-name "$1" --query 'AccessKeyMetadata[].AccessKeyId' --output text
}
delete_keys() {
  local user="$1" key_id
  shift
  for key_id in "$@"; do
    aws iam delete-access-key --user-name "$user" --access-key-id "$key_id"
  done
}
# 값을 명령 인자로 주면 프로세스 목록에 보인다. 나만 읽는 임시 파일로 넘긴다.
put_secret_parameter() {
  printf '{"Name":"%s","Value":"%s","Type":"SecureString","Overwrite":true}' "$1" "$2" > "$parameter_input"
  aws ssm put-parameter --cli-input-json "file://$parameter_input" >/dev/null
}

umask 077
parameter_input="$(mktemp)"
trap 'rm -f "$parameter_input"' EXIT
mkdir -p "$(dirname "$CREDENTIALS")"
next_credentials="$(mktemp "$CREDENTIALS.XXXXXX")"
for name in "${SERVICE_ADMINS[@]}"; do
  user="meterengine-$name"
  old_keys="$(key_ids "$user")"
  read -r key_id secret <<< "$(new_key "$user")"
  printf '[%s]\naws_access_key_id = %s\naws_secret_access_key = %s\n\n' "$user" "$key_id" "$secret" >> "$next_credentials"
  # shellcheck disable=SC2086
  delete_keys "$user" $old_keys
  echo "$user: work/aws/credentials"
done
mv "$next_credentials" "$CREDENTIALS"

for name in "${MACHINE_USERS[@]}"; do
  user="meterengine-$name"
  old_keys="$(key_ids "$user")"
  read -r key_id secret <<< "$(new_key "$user")"
  # 계정마다 키는 둘까지다. 저장하지 못한 키를 남기면 다음에 새로 만들지 못한다.
  if ! { put_secret_parameter "/meterengine/$name/access-key-id" "$key_id" \
    && put_secret_parameter "/meterengine/$name/secret-access-key" "$secret"; }; then
    delete_keys "$user" "$key_id"
    exit 1
  fi
  # shellcheck disable=SC2086
  delete_keys "$user" $old_keys
  echo "$user: 파라미터 스토어 /meterengine/$name/"
done

# 개인 AWS 계정

이 포크의 ClickHouse 백업과 backend 이미지를 두는 개인 AWS 계정(시드니, `ap-southeast-2`)의 구성이다. 원래 팀의 AWS 계정과는 이어져 있지 않다. 로그인한 계정이 다르면 Terraform과 스크립트가 멈춘다.

| 파일 | 내용 |
| --- | --- |
| `main.tf` | 백업 버킷과, 그 버킷에 백업만 쓰고 읽는 계정 |
| `image-registry.tf` | backend 이미지 저장소(ECR), 이미지를 올리는 GitHub Actions의 역할, 받아 가는 계정 |
| `service-admins.tf` | 서비스마다의 담당자 계정 |
| `issue-keys.sh` | 키를 새로 만들어 둘 곳에 넣고 앞의 키를 지운다 |

## 누가 무엇을 하는가

| 계정이나 역할 | 할 수 있는 것 | 자격을 두는 곳 |
| --- | --- | --- |
| `meterengine-s3-admin` | 백업 버킷을 관리한다 | `work/aws/credentials` |
| `meterengine-ecr-admin` | 이미지 저장소를 관리한다 | `work/aws/credentials` |
| `meterengine-parameter-store-admin` | `/meterengine` 아래의 파라미터를 관리한다 | `work/aws/credentials` |
| `meterengine-clickhouse-backup` | 백업을 쓰고 읽는다. 지우지 못한다 | 파라미터 스토어 |
| `meterengine-image-pull` | 이미지를 받기만 한다 | 파라미터 스토어 |
| `meterengine-image-push`(역할) | 이미지를 올린다. 이 포크의 transition에서 돈 GitHub Actions만 쓴다 | 없음. 실행할 때마다 OIDC로 잠깐 받는다 |

- 계정 번호는 `work/aws/account-id`에만 적는다. 이 저장소가 공개라 커밋하는 파일에는 적지 않는다.
- `work/`는 커밋되지 않는다. 담당자의 키는 이 노트북에만 있다.
- 이 계정의 가입 방식에서는 IAM 사용자가 웹 화면에 로그인하지 못한다. 그래서 비밀번호가 없고 액세스 키만 있다.

## 만들기

```
aws login --profile meterengine --region ap-southeast-2
cd deploy/aws
eval "$(aws configure export-credentials --profile meterengine --format env)"
export TF_VAR_account_id="$(cat ../../work/aws/account-id)"
terraform init && terraform apply
./issue-keys.sh
../kubernetes/scripts/load-aws-secrets.sh
```

- Terraform의 상태 파일은 커밋하지 않는다. 적용한 노트북의 이 폴더에만 있다.
- 키가 샜으면 `issue-keys.sh`와 `load-aws-secrets.sh`를 차례로 다시 실행한다. 모든 계정의 키가 바뀌고 앞의 키는 쓸 수 없게 된다.

담당자로 명령을 내릴 때는 레포 루트에서 이렇게 한다.

```
AWS_SHARED_CREDENTIALS_FILE=work/aws/credentials AWS_REGION=ap-southeast-2 \
  aws --profile meterengine-ecr-admin ecr describe-images --repository-name meterengine-backend
```

# ClickHouse의 백업을 둘 S3 버킷과, 그 버킷에만 쓰고 읽는 계정을 만든다.
terraform {
  required_version = ">= 1.10"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

provider "aws" {
  region = var.region
  # 로그인한 계정이 이 번호가 아니면 멈춘다. 원래 팀의 계정에 잘못 적용하지 않게 한다.
  allowed_account_ids = [var.account_id]
  default_tags {
    tags = { project = "meterengine" }
  }
}

variable "account_id" {
  description = "적용할 개인 계정의 번호. 공개 저장소라 기본값을 적지 않는다"
  type        = string
}

variable "region" {
  description = "AWS의 새 가입 방식은 한국 계정의 리전을 시드니로 고정한다"
  type        = string
  default     = "ap-southeast-2"
}

variable "backup_retention_days" {
  description = "백업 하나하나가 전체 백업이라 오래된 것을 지워도 남은 백업으로 복구할 수 있다"
  type        = number
  default     = 7
}

data "aws_caller_identity" "current" {}

resource "aws_s3_bucket" "backup" {
  # 버킷 이름은 전 세계에서 하나뿐이어야 해서 계정 번호를 붙인다.
  bucket = "meterengine-backup-${data.aws_caller_identity.current.account_id}"

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3_bucket_public_access_block" "backup" {
  bucket                  = aws_s3_bucket.backup.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# 백업 계정의 키가 새어 백업을 덮어써도 앞의 내용이 남게 한다.
resource "aws_s3_bucket_versioning" "backup" {
  bucket = aws_s3_bucket.backup.id
  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "backup" {
  bucket     = aws_s3_bucket.backup.id
  depends_on = [aws_s3_bucket_versioning.backup]

  rule {
    id     = "expire-old-backups"
    status = "Enabled"
    filter {}
    expiration {
      days = var.backup_retention_days
    }
    noncurrent_version_expiration {
      noncurrent_days = var.backup_retention_days
    }
    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }
}

resource "aws_iam_user" "clickhouse_backup" {
  name = "meterengine-clickhouse-backup"
}

data "aws_iam_policy_document" "clickhouse_backup" {
  statement {
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.backup.arn]
  }
  statement {
    actions   = ["s3:GetObject", "s3:PutObject", "s3:AbortMultipartUpload"]
    resources = ["${aws_s3_bucket.backup.arn}/clickhouse/*"]
  }
  # ClickHouse는 백업하는 동안 잠금 파일을 두었다가 지운다. 백업 자체는 지우지 못하게 한다.
  statement {
    actions   = ["s3:DeleteObject"]
    resources = ["${aws_s3_bucket.backup.arn}/clickhouse/*/.lock"]
  }
}

resource "aws_iam_user_policy" "clickhouse_backup" {
  name   = "backup-bucket-only"
  user   = aws_iam_user.clickhouse_backup.name
  policy = data.aws_iam_policy_document.clickhouse_backup.json
}

output "backup_bucket" {
  value = aws_s3_bucket.backup.bucket
}

output "backup_user" {
  value = aws_iam_user.clickhouse_backup.name
}

# 서비스마다 담당자 계정을 따로 둔다. 키 하나가 새어도 그 서비스의 미터엔진 자원 밖으로는 번지지 않는다.
# 키는 Terraform으로 만들지 않는다. 만들면 상태 파일에 값이 남는다. issue-admin-keys.sh가 만든다.
locals {
  parameter_path = "/meterengine"
  parameter_arn  = "arn:aws:ssm:${var.region}:${data.aws_caller_identity.current.account_id}:parameter${local.parameter_path}"

  service_admins = {
    s3 = [
      {
        actions   = ["s3:*"]
        resources = [aws_s3_bucket.backup.arn, "${aws_s3_bucket.backup.arn}/*"]
      },
    ]
    ecr = [
      {
        actions   = ["ecr:*"]
        resources = [aws_ecr_repository.backend.arn]
      },
      {
        actions   = ["ecr:GetAuthorizationToken"]
        resources = ["*"]
      },
    ]
    parameter-store = [
      {
        actions   = ["ssm:GetParameter", "ssm:GetParameters", "ssm:GetParametersByPath", "ssm:GetParameterHistory", "ssm:PutParameter", "ssm:DeleteParameter"]
        resources = [local.parameter_arn, "${local.parameter_arn}/*"]
      },
      {
        actions   = ["ssm:DescribeParameters"]
        resources = ["*"]
      },
    ]
  }
}

data "aws_iam_policy_document" "service_admin" {
  for_each = local.service_admins

  dynamic "statement" {
    for_each = each.value
    content {
      actions   = statement.value.actions
      resources = statement.value.resources
    }
  }
}

resource "aws_iam_user" "service_admin" {
  for_each = local.service_admins
  name     = "meterengine-${each.key}-admin"
}

resource "aws_iam_user_policy" "service_admin" {
  for_each = local.service_admins
  name     = "manage-meterengine-${each.key}"
  user     = aws_iam_user.service_admin[each.key].name
  policy   = data.aws_iam_policy_document.service_admin[each.key].json
}

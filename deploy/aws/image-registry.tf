# backend 이미지를 두는 저장소와, 거기에 올리는 GitHub Actions의 역할, 받아 가는 클러스터의 계정을 만든다.
variable "github_repository" {
  # GitHub가 이름 뒤에 바뀌지 않는 번호를 붙여 보낸다. 같은 이름으로 다시 만든 저장소는 번호가 달라 받지 못한다.
  # 값은 `gh api repos/moonino/meterengine/actions/oidc/customization/sub`의 sub_claim_prefix에서 본다.
  description = "이미지를 올릴 수 있는 단 하나의 저장소"
  type        = string
  default     = "moonino@119645011/meterengine@1495794093"
}

variable "kept_image_count" {
  description = "되돌릴 수 있게 남겨 둘 이미지 수"
  type        = number
  default     = 10
}

resource "aws_ecr_repository" "backend" {
  name = "meterengine-backend"
  # 태그가 커밋 번호라 한 번 올린 태그의 내용은 바뀌지 않아야 한다.
  image_tag_mutability = "IMMUTABLE"
}

resource "aws_ecr_lifecycle_policy" "backend" {
  repository = aws_ecr_repository.backend.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1
      selection = {
        tagStatus      = "tagged"
        tagPatternList = ["*"]
        countType      = "imageCountMoreThan"
        countNumber    = var.kept_image_count
      }
      action = { type = "expire" }
    }]
  })
}

# GitHub Actions가 실행될 때마다 잠깐 쓰는 자격을 받는다. GitHub에 AWS 키를 저장하지 않는다.
resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

data "aws_iam_policy_document" "github_trust" {
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]
    principals {
      type        = "Federated"
      identifiers = [aws_iam_openid_connect_provider.github.arn]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }
    # transition 브랜치에서 돈 것만 받는다. PR이나 다른 저장소는 받지 못한다.
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = ["repo:${var.github_repository}:ref:refs/heads/transition"]
    }
  }
}

resource "aws_iam_role" "image_push" {
  name               = "meterengine-image-push"
  assume_role_policy = data.aws_iam_policy_document.github_trust.json
}

data "aws_iam_policy_document" "image_pull" {
  statement {
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }
  statement {
    actions   = ["ecr:BatchCheckLayerAvailability", "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer"]
    resources = [aws_ecr_repository.backend.arn]
  }
}

data "aws_iam_policy_document" "image_push" {
  source_policy_documents = [data.aws_iam_policy_document.image_pull.json]
  statement {
    actions   = ["ecr:InitiateLayerUpload", "ecr:UploadLayerPart", "ecr:CompleteLayerUpload", "ecr:PutImage", "ecr:DescribeImages"]
    resources = [aws_ecr_repository.backend.arn]
  }
}

resource "aws_iam_role_policy" "image_push" {
  name   = "push-backend-image"
  role   = aws_iam_role.image_push.id
  policy = data.aws_iam_policy_document.image_push.json
}

resource "aws_iam_user" "image_pull" {
  name = "meterengine-image-pull"
}

resource "aws_iam_user_policy" "image_pull" {
  name   = "pull-backend-image"
  user   = aws_iam_user.image_pull.name
  policy = data.aws_iam_policy_document.image_pull.json
}

output "backend_image_repository" {
  value = aws_ecr_repository.backend.repository_url
}

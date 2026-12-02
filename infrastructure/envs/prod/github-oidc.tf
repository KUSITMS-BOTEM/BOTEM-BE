# GitHub Actions 배포가 장기 키 없이 AWS에 접근하도록 하는 OIDC 연동 (#328)

resource "aws_iam_openid_connect_provider" "github" {
  url             = "https://token.actions.githubusercontent.com"
  client_id_list  = ["sts.amazonaws.com"]
  thumbprint_list = ["ab9d0263244dd0326eb67015705a667e79cfe998"]
}

# develop 브랜치의 이 저장소 워크플로만 맡을 수 있다(조직·저장소 ID까지 고정)
resource "aws_iam_role" "github_deploy" {
  name = "botem-github-deploy-oidc-role"

  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect    = "Allow"
        Principal = { Federated = aws_iam_openid_connect_provider.github.arn }
        Action    = "sts:AssumeRoleWithWebIdentity"
        Condition = {
          StringEquals = {
            "token.actions.githubusercontent.com:aud" = "sts.amazonaws.com"
            "token.actions.githubusercontent.com:sub" = "repo:KUSITMS-BOTEM@340158290/BOTEM-BE@1411914265:ref:refs/heads/develop"
          }
        }
      },
    ]
  })
}

# 이미지 push, 배포 중 SSH 허용, 마이그레이션 배포 전 스냅샷(Phase 1, #321)
resource "aws_iam_policy" "github_deploy" {
  name = "botem-github-deploy-oidc"

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "EcrLogin"
        Effect   = "Allow"
        Action   = "ecr:GetAuthorizationToken"
        Resource = "*"
      },
      {
        Sid      = "EcrPush"
        Effect   = "Allow"
        Action   = ["ecr:BatchCheckLayerAvailability", "ecr:InitiateLayerUpload", "ecr:UploadLayerPart", "ecr:CompleteLayerUpload", "ecr:PutImage", "ecr:BatchGetImage"]
        Resource = aws_ecr_repository.app.arn
      },
      {
        Sid      = "DeploySshIngress"
        Effect   = "Allow"
        Action   = ["ec2:AuthorizeSecurityGroupIngress", "ec2:RevokeSecurityGroupIngress"]
        Resource = aws_security_group.ec2.arn
      },
      {
        Sid      = "PreDeploySnapshotCreate"
        Effect   = "Allow"
        Action   = ["rds:CreateDBSnapshot", "rds:AddTagsToResource"]
        Resource = [aws_db_instance.main.arn, "arn:aws:rds:ap-northeast-2:383531385263:snapshot:botem-predeploy-*"]
      },
      {
        Sid      = "PreDeploySnapshotCleanup"
        Effect   = "Allow"
        Action   = "rds:DeleteDBSnapshot"
        Resource = "arn:aws:rds:ap-northeast-2:383531385263:snapshot:botem-predeploy-*"
      },
      {
        Sid      = "PreDeploySnapshotRead"
        Effect   = "Allow"
        Action   = "rds:DescribeDBSnapshots"
        Resource = "*"
      },
    ]
  })
}

resource "aws_iam_role_policy_attachment" "github_deploy" {
  role       = aws_iam_role.github_deploy.name
  policy_arn = aws_iam_policy.github_deploy.arn
}

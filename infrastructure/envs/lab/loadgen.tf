# k6는 앱 인스턴스·개발자 로컬 네트워크와 분리된 lab VPC에서만 실행한다.
# 기본값을 false로 두어 일반 lab 기동에는 추가 비용이 발생하지 않는다.

variable "enable_load_generator" {
  description = "lab VPC 안의 k6 부하 발생기 인스턴스를 기동할지 여부"
  type        = bool
  default     = false
}

variable "load_generator_instance_type" {
  description = "k6 부하 발생기 EC2 인스턴스 유형"
  type        = string
  default     = "c7i.large"
}

variable "k6_version" {
  description = "부하 발생기에 설치할 k6 버전"
  type        = string
  default     = "0.57.0"
}

variable "loadtest_environment_parameter_name" {
  description = "k6 실행에 필요한 DB·JWT 값만 담은 lab SecureString 이름"
  type        = string
  default     = "/botem/lab/loadtest-env"
}

resource "aws_security_group" "load_generator" {
  name        = "botem-lab-loadgen"
  description = "No inbound traffic; allows the k6 load generator to reach the lab ALB and AWS APIs"
  vpc_id      = aws_vpc.lab.id

  tags = { Name = "botem-lab-loadgen" }
}

# SSH는 열지 않는다. k6 실행과 결과 회수는 Session Manager로만 수행한다.
resource "aws_vpc_security_group_egress_rule" "load_generator_all" {
  security_group_id = aws_security_group.load_generator.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "-1"
  description       = "Download k6 and reach the lab ALB, SSM, and CloudWatch APIs"
}

resource "aws_iam_role" "load_generator" {
  name = "botem-lab-loadgen"

  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect    = "Allow"
        Principal = { Service = "ec2.amazonaws.com" }
        Action    = "sts:AssumeRole"
      },
    ]
  })
}

resource "aws_iam_instance_profile" "load_generator" {
  name = "botem-lab-loadgen"
  role = aws_iam_role.load_generator.name
}

# SSM Session Manager 연결에만 필요한 권한이다. Parameter Store·S3·DB 접근 권한은 주지 않는다.
resource "aws_iam_role_policy" "load_generator_session" {
  name = "botem-lab-loadgen-session-manager"
  role = aws_iam_role.load_generator.id

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid    = "MaintainSessionManagerConnection"
        Effect = "Allow"
        Action = [
          "ssm:UpdateInstanceInformation",
          "ssmmessages:CreateControlChannel",
          "ssmmessages:CreateDataChannel",
          "ssmmessages:OpenControlChannel",
          "ssmmessages:OpenDataChannel",
        ]
        Resource = "*"
      },
    ]
  })
}

# 앱 환경 전체가 아닌 시드·JWT 생성에 필요한 값만 담은 전용 Parameter만 읽는다.
resource "aws_iam_role_policy" "load_generator_environment" {
  name = "botem-lab-loadgen-environment"
  role = aws_iam_role.load_generator.id

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "ReadLoadtestEnvironment"
        Effect   = "Allow"
        Action   = "ssm:GetParameter"
        Resource = "arn:aws:ssm:${var.region}:*:parameter${var.loadtest_environment_parameter_name}"
      },
      {
        Sid      = "DecryptLoadtestEnvironment"
        Effect   = "Allow"
        Action   = "kms:Decrypt"
        Resource = "*"
        Condition = {
          StringEquals = {
            "kms:ViaService" = "ssm.${var.region}.amazonaws.com"
          }
        }
      },
    ]
  })
}

resource "aws_instance" "load_generator" {
  count = var.enable_load_generator ? 1 : 0

  ami                         = data.aws_ami.amazon_linux_2023.id
  instance_type               = var.load_generator_instance_type
  subnet_id                   = aws_subnet.public[0].id
  associate_public_ip_address = true
  iam_instance_profile        = aws_iam_instance_profile.load_generator.name
  vpc_security_group_ids      = [aws_security_group.load_generator.id]
  # user-data는 k6 실행 환경 그 자체이므로 바뀌면 기존 인스턴스를 교체해 다시 실행한다.
  user_data_replace_on_change = true

  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
    instance_metadata_tags      = "disabled"
  }

  user_data = templatefile("${path.module}/loadgen-user-data.sh.tftpl", {
    k6_version                          = var.k6_version
    loadtest_environment_parameter_name = var.loadtest_environment_parameter_name
    region                              = var.region
  })

  tags = { Name = "botem-lab-loadgen" }

  depends_on = [
    aws_iam_role_policy.load_generator_session,
    aws_iam_role_policy.load_generator_environment,
  ]
}

output "lab_load_generator_instance_id" {
  description = "Session Manager로 접속할 k6 부하 발생기 인스턴스 ID"
  value       = try(aws_instance.load_generator[0].id, null)
}

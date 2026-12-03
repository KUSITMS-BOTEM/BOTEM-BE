# lab 앱 인스턴스는 ALB 뒤에서만 동작한다. 환경 변수 값은 Terraform State에 넣지 않고
# 운영자가 SSM SecureString(/botem/lab/application-env)에 직접 등록한다.

variable "app_image_tag" {
  description = "lab에서 실행할 botem-be ECR 이미지 태그"
  type        = string
}

variable "ecr_repository_name" {
  description = "lab 인스턴스가 읽을 ECR 저장소 이름"
  type        = string
  default     = "botem-be"
}

variable "app_environment_parameter_name" {
  description = "Docker --env-file 형식의 lab 앱 환경 변수를 담은 SSM SecureString 이름"
  type        = string
  default     = "/botem/lab/application-env"
}

variable "app_instance_type" {
  description = "lab 앱 인스턴스 유형"
  type        = string
  default     = "t3.small"
}

# RDS·Valkey endpoint와 SSM 환경 파일을 준비한 뒤에만 앱 인스턴스를 시작한다.
# 기본값은 false라 첫 apply에서 비정상 인스턴스가 반복 기동되는 것을 막는다.
variable "enable_app_asg" {
  description = "lab 앱 Auto Scaling Group을 기동할지 여부"
  type        = bool
  default     = false
}

data "aws_ami" "amazon_linux_2023" {
  most_recent = true
  owners      = ["amazon"]

  filter {
    name   = "name"
    values = ["al2023-ami-2023.*-kernel-6.1-x86_64"]
  }

  filter {
    name   = "architecture"
    values = ["x86_64"]
  }
}

data "aws_ecr_repository" "app" {
  name = var.ecr_repository_name
}

resource "aws_iam_role" "app" {
  name = "botem-lab-app"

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

resource "aws_iam_instance_profile" "app" {
  name = "botem-lab-app"
  role = aws_iam_role.app.name
}

resource "aws_iam_role_policy" "app_ecr_pull" {
  name = "botem-lab-app-ecr-pull"
  role = aws_iam_role.app.id

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "GetRegistryAuthorizationToken"
        Effect   = "Allow"
        Action   = "ecr:GetAuthorizationToken"
        Resource = "*"
      },
      {
        Sid    = "PullOnlyConfiguredRepository"
        Effect = "Allow"
        Action = [
          "ecr:BatchCheckLayerAvailability",
          "ecr:BatchGetImage",
          "ecr:GetDownloadUrlForLayer",
        ]
        Resource = data.aws_ecr_repository.app.arn
      },
    ]
  })
}

# SSH를 열지 않고 Session Manager 연결을 유지하는 데 필요한 최소 권한이다.
// AmazonSSMManagedInstanceCore에는 모든 Parameter의 GetParameter 권한이 포함되어 사용하지 않는다.
resource "aws_iam_role_policy" "app_ssm_session" {
  name = "botem-lab-app-session-manager"
  role = aws_iam_role.app.id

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

resource "aws_iam_role_policy" "app_environment" {
  name = "botem-lab-app-environment"
  role = aws_iam_role.app.id

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "ReadLabApplicationEnvironment"
        Effect   = "Allow"
        Action   = "ssm:GetParameter"
        Resource = "arn:aws:ssm:${var.region}:*:parameter${var.app_environment_parameter_name}"
      },
      {
        Sid      = "DecryptLabApplicationEnvironment"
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

resource "aws_launch_template" "app" {
  name_prefix   = "botem-lab-app-"
  image_id      = data.aws_ami.amazon_linux_2023.id
  instance_type = var.app_instance_type

  iam_instance_profile {
    arn = aws_iam_instance_profile.app.arn
  }

  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 2
    instance_metadata_tags      = "disabled"
  }

  network_interfaces {
    associate_public_ip_address = true
    security_groups             = [aws_security_group.app.id]
  }

  user_data = base64encode(templatefile("${path.module}/user-data.sh.tftpl", {
    app_environment_parameter_name = var.app_environment_parameter_name
    app_image                      = "${data.aws_ecr_repository.app.repository_url}:${var.app_image_tag}"
    ecr_registry                   = split("/", data.aws_ecr_repository.app.repository_url)[0]
    region                         = var.region
    use_local_redis                = local.use_local_redis
    read_replica_enabled           = local.read_replica_enabled
  }))

  tag_specifications {
    resource_type = "instance"

    tags = { Name = "botem-lab-app" }
  }

  update_default_version = true
}

resource "aws_autoscaling_group" "app" {
  count = var.enable_app_asg ? 1 : 0

  name                      = "botem-lab-app"
  desired_capacity          = local.app_desired_capacity
  max_size                  = local.app_max_capacity
  min_size                  = local.app_min_capacity
  health_check_grace_period = 180
  health_check_type         = "ELB"
  target_group_arns         = [aws_lb_target_group.app.arn]
  vpc_zone_identifier       = aws_subnet.public[*].id

  launch_template {
    id      = aws_launch_template.app.id
    version = aws_launch_template.app.latest_version
  }

  instance_refresh {
    strategy = "Rolling"

    preferences {
      min_healthy_percentage = 100
      instance_warmup        = 180
    }
  }

  tag {
    key                 = "Name"
    value               = "botem-lab-app"
    propagate_at_launch = true
  }

  depends_on = [
    aws_iam_role_policy.app_ecr_pull,
    aws_iam_role_policy.app_ssm_session,
    aws_iam_role_policy.app_environment,
  ]
}

resource "aws_autoscaling_policy" "app_cpu" {
  count = var.enable_app_asg && local.topology != "s0" ? 1 : 0

  name                   = "botem-lab-app-cpu-60"
  autoscaling_group_name = aws_autoscaling_group.app[0].name
  policy_type            = "TargetTrackingScaling"

  target_tracking_configuration {
    predefined_metric_specification {
      predefined_metric_type = "ASGAverageCPUUtilization"
    }

    target_value = 60
  }
}

output "lab_app_environment_parameter_name" {
  description = "운영자가 SecureString으로 등록할 Docker 환경 파일의 SSM Parameter 이름"
  value       = var.app_environment_parameter_name
}

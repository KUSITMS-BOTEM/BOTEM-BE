# 운영은 AWS 기본 VPC를 쓴다. 기본 VPC·서브넷은 AWS가 만든 리소스라 가져오지 않고 조회만 한다.
# 보안 그룹은 콘솔에서 만든 설정을 그대로 옮겼다(#328). 넓게 열린 규칙은 별도 이슈에서 좁힌다

data "aws_vpc" "default" {
  default = true
}

# 웹(80·443)과 운영자 SSH.
# 배포 워크플로가 배포 중에만 러너 IP의 SSH 규칙을 넣었다 빼므로 들어오는 규칙 변경은 무시한다.
# 무시하지 않으면 배포 중 plan에 차이가 생기고, 그때 apply하면 배포가 끊긴다
resource "aws_security_group" "ec2" {
  name        = "botem-ec2-secruity-group"
  description = "ec2-security"
  vpc_id      = data.aws_vpc.default.id

  ingress = [
    {
      cidr_blocks      = ["0.0.0.0/0"]
      description      = ""
      from_port        = 443
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "tcp"
      security_groups  = []
      self             = false
      to_port          = 443
    },
    {
      cidr_blocks      = ["0.0.0.0/0"]
      description      = ""
      from_port        = 80
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "tcp"
      security_groups  = []
      self             = false
      to_port          = 80
    },
    {
      cidr_blocks      = ["211.234.188.46/32"]
      description      = ""
      from_port        = 22
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "tcp"
      security_groups  = []
      self             = false
      to_port          = 22
    },
  ]

  egress = [
    {
      cidr_blocks      = ["0.0.0.0/0"]
      description      = ""
      from_port        = 0
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "-1"
      security_groups  = []
      self             = false
      to_port          = 0
    },
  ]

  lifecycle {
    ignore_changes = [ingress]
  }
}

# EC2 생성 마법사가 만든 그룹. SSH가 전체에 열려 있어 별도 이슈에서 정리한다
resource "aws_security_group" "ec2_launch_wizard" {
  name        = "launch-wizard-1"
  description = "launch-wizard-1 created 2026-10-31T12:50:43.790Z"
  vpc_id      = data.aws_vpc.default.id

  ingress = [
    {
      cidr_blocks      = ["0.0.0.0/0"]
      description      = ""
      from_port        = 22
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "tcp"
      security_groups  = []
      self             = false
      to_port          = 22
    },
  ]

  egress = [
    {
      cidr_blocks      = ["0.0.0.0/0"]
      description      = ""
      from_port        = 0
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "-1"
      security_groups  = []
      self             = false
      to_port          = 0
    },
  ]
}

# RDS 접근. 3306이 전체 대역에 열려 있지만 RDS가 공개 접근 꺼짐이라 VPC 안에서만 닿는다. 별도 이슈에서 EC2 그룹으로 좁힌다
resource "aws_security_group" "rds" {
  name        = "botem-rds-sg"
  description = "rds-sg"
  vpc_id      = data.aws_vpc.default.id

  ingress = [
    {
      cidr_blocks      = ["0.0.0.0/0"]
      description      = ""
      from_port        = 3306
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "tcp"
      security_groups  = []
      self             = false
      to_port          = 3306
    },
  ]

  egress = [
    {
      cidr_blocks      = ["0.0.0.0/0"]
      description      = ""
      from_port        = 0
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "-1"
      security_groups  = []
      self             = false
      to_port          = 0
    },
  ]
}

# RDS 콘솔의 'EC2 연결' 기능이 만든 한 쌍. ec2-rds-1이 EC2에 붙어 있지 않아 지금은 쓰이지 않는다(정리 후보)
resource "aws_security_group" "rds_ec2" {
  name        = "rds-ec2-1"
  description = "Security group attached to database-1 to allow EC2 instances with specific security groups attached to connect to the database. Modification could lead to connection loss."
  vpc_id      = data.aws_vpc.default.id

  ingress = [
    {
      cidr_blocks      = []
      description      = "Rule to allow connections from EC2 instances with sg-08065127716fb1f8b attached"
      from_port        = 3306
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "tcp"
      security_groups  = [aws_security_group.ec2_rds.id]
      self             = false
      to_port          = 3306
    },
  ]

  egress = []
}

resource "aws_security_group" "ec2_rds" {
  name        = "ec2-rds-1"
  description = "Security group attached to instances to securely connect to database-1. Modification could lead to connection loss."
  vpc_id      = data.aws_vpc.default.id

  ingress = []

  egress = [
    {
      cidr_blocks      = []
      description      = "Rule to allow connections to database-1 from any instances this security group is attached to"
      from_port        = 3306
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "tcp"
      security_groups  = ["sg-04aac0a9f2a1b7352"] # rds-ec2-1 (서로 참조해 순환이 생겨 ID로 둔다)
      self             = false
      to_port          = 3306
    },
  ]
}

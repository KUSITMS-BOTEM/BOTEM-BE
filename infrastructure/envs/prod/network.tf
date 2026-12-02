# 운영은 AWS 기본 VPC를 쓴다. 기본 VPC·서브넷은 AWS가 만든 리소스라 가져오지 않고 조회만 한다.
# 보안 그룹은 콘솔에서 만든 설정을 그대로 옮겼다(#328). 넓게 열린 규칙은 별도 이슈에서 좁힌다

data "aws_vpc" "default" {
  default = true
}

# 웹(80·443) 보안 그룹. 규칙은 아래에서 하나씩 리소스로 관리한다.
# 배포 워크플로가 배포 중에만 러너 IP의 SSH 규칙을 넣었다 빼므로, 그룹에 들어오는 규칙 전체(ingress)는 관리하지 않는다.
# 이렇게 하면 Terraform은 자기가 만든 규칙만 보고 배포의 임시 규칙에는 간섭하지 않는다 (#349)
resource "aws_security_group" "ec2" {
  name        = "botem-ec2-secruity-group"
  description = "ec2-security"
  vpc_id      = data.aws_vpc.default.id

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

resource "aws_vpc_security_group_ingress_rule" "ec2_http" {
  security_group_id = aws_security_group.ec2.id
  ip_protocol       = "tcp"
  from_port         = 80
  to_port           = 80
  cidr_ipv4         = "0.0.0.0/0"
}

resource "aws_vpc_security_group_ingress_rule" "ec2_https" {
  security_group_id = aws_security_group.ec2.id
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  cidr_ipv4         = "0.0.0.0/0"
}

# RDS 접근은 앱 서버(EC2 보안 그룹)에서 오는 연결만 허용한다 (#349)
resource "aws_security_group" "rds" {
  name        = "botem-rds-sg"
  description = "rds-sg"
  vpc_id      = data.aws_vpc.default.id

  ingress = [
    {
      cidr_blocks      = []
      description      = "botem app server"
      from_port        = 3306
      ipv6_cidr_blocks = []
      prefix_list_ids  = []
      protocol         = "tcp"
      security_groups  = [aws_security_group.ec2.id]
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

# 확장 테스트(lab) 네트워크. 운영 기본 VPC와 겹치지 않는 별도 VPC, 2개 AZ.
# - 퍼블릭 서브넷: ALB와 앱 인스턴스. 앱은 Grafana Cloud로 지표를 보내야 해 인터넷 송신이 필요하고,
#   NAT Gateway(시간당 과금, 1개면 AZ 장애 실험이 왜곡됨) 대신 퍼블릭 IPv4를 쓴다. 들어오는 연결은 ALB 그룹에서만 허용한다
# - 프라이빗 서브넷: RDS·ElastiCache. 인터넷 경로 없음
# 운영과 다른 권장 구조(프라이빗 + NAT)라는 점은 기록 문서에 남긴다

variable "vpc_cidr" {
  type    = string
  default = "10.20.0.0/16"
}

data "aws_availability_zones" "available" {
  state = "available"
}

locals {
  azs = slice(data.aws_availability_zones.available.names, 0, 2)
}

resource "aws_vpc" "lab" {
  cidr_block           = var.vpc_cidr
  enable_dns_support   = true
  enable_dns_hostnames = true

  tags = { Name = "botem-lab" }
}

resource "aws_internet_gateway" "lab" {
  vpc_id = aws_vpc.lab.id

  tags = { Name = "botem-lab" }
}

resource "aws_subnet" "public" {
  count = length(local.azs)

  vpc_id                  = aws_vpc.lab.id
  availability_zone       = local.azs[count.index]
  cidr_block              = cidrsubnet(var.vpc_cidr, 8, count.index)
  map_public_ip_on_launch = true

  tags = { Name = "botem-lab-public-${local.azs[count.index]}" }
}

resource "aws_subnet" "private" {
  count = length(local.azs)

  vpc_id            = aws_vpc.lab.id
  availability_zone = local.azs[count.index]
  cidr_block        = cidrsubnet(var.vpc_cidr, 8, count.index + 10)

  tags = { Name = "botem-lab-private-${local.azs[count.index]}" }
}

resource "aws_route_table" "public" {
  vpc_id = aws_vpc.lab.id

  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.lab.id
  }

  tags = { Name = "botem-lab-public" }
}

resource "aws_route_table_association" "public" {
  count = length(aws_subnet.public)

  subnet_id      = aws_subnet.public[count.index].id
  route_table_id = aws_route_table.public.id
}

# 프라이빗 서브넷은 VPC 내부 경로만 있다(기본 라우팅 테이블 사용)

# S3 Gateway 엔드포인트는 무료다. ECR 이미지 레이어와 업로드 파일을 인터넷을 거치지 않고 받는다
resource "aws_vpc_endpoint" "s3" {
  vpc_id            = aws_vpc.lab.id
  service_name      = "com.amazonaws.${var.region}.s3"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = [aws_route_table.public.id]

  tags = { Name = "botem-lab-s3" }
}

output "vpc_id" {
  value = aws_vpc.lab.id
}

output "public_subnet_ids" {
  value = aws_subnet.public[*].id
}

output "private_subnet_ids" {
  value = aws_subnet.private[*].id
}

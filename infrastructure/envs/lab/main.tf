# 확장 테스트 환경. 테스트할 때만 만들고 끝나면 destroy한다. 운영 리소스를 참조하거나 변경하지 않는다

terraform {
  # RDS password_wo를 쓰려면 Terraform 1.11 이상이 필요하다.
  required_version = ">= 1.11"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }

  # bucket은 계정 ID가 들어가 backend.hcl(커밋하지 않음)로 넘긴다: terraform init -backend-config=backend.hcl
  backend "s3" {
    key          = "lab/terraform.tfstate"
    region       = "ap-northeast-2"
    encrypt      = true
    use_lockfile = true
  }
}

provider "aws" {
  region = var.region

  default_tags {
    tags = {
      Project     = "botem"
      Environment = "lab"
      ManagedBy   = "terraform"
    }
  }
}

variable "region" {
  type    = string
  default = "ap-northeast-2"
}

# S0~S3는 코드·합성 데이터·부하 프로필은 같게 두고 인프라 구성만 바꿔 비교한다.
# 기본값은 현재 확장 구성을 보존하는 S3다.
variable "loadtest_topology" {
  description = "부하 테스트 구성: s0(기준선), s1(수평 확장), s2(고가용성), s3(읽기 분산)"
  type        = string
  default     = "s3"

  validation {
    condition     = contains(["s0", "s1", "s2", "s3"], lower(var.loadtest_topology))
    error_message = "loadtest_topology는 s0, s1, s2, s3 중 하나여야 합니다."
  }
}

locals {
  topology             = lower(var.loadtest_topology)
  use_local_redis      = local.topology == "s0"
  shared_cache_enabled = local.topology != "s0"
  multi_az_enabled     = contains(["s2", "s3"], local.topology)
  read_replica_enabled = local.topology == "s3"
  app_desired_capacity = local.topology == "s0" ? 1 : 2
  app_min_capacity     = local.topology == "s0" ? 1 : 2
  app_max_capacity     = local.topology == "s0" ? 1 : 4
}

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

# prod·lab 환경의 Terraform State를 보관하는 S3 버킷.
# State 버킷은 자기 자신의 State를 담을 수 없어 이 디렉터리만 로컬 State로 관리한다(README 참고)

terraform {
  required_version = ">= 1.10"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

provider "aws" {
  region = var.region

  default_tags {
    tags = {
      Project     = "botem"
      Environment = "shared"
      ManagedBy   = "terraform"
    }
  }
}

# 계정 ID를 코드에 적지 않고 버킷 이름을 계정마다 유일하게 만든다
data "aws_caller_identity" "current" {}

resource "aws_s3_bucket" "state" {
  bucket = "botem-terraform-state-${data.aws_caller_identity.current.account_id}"

  lifecycle {
    prevent_destroy = true
  }
}

# State가 잘못 덮어써졌을 때 이전 버전으로 되돌릴 수 있도록 버전 관리를 켠다
resource "aws_s3_bucket_versioning" "state" {
  bucket = aws_s3_bucket.state.id

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "state" {
  bucket = aws_s3_bucket.state.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_public_access_block" "state" {
  bucket = aws_s3_bucket.state.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_ownership_controls" "state" {
  bucket = aws_s3_bucket.state.id

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

# State에는 리소스 속성이 그대로 담기므로 암호화되지 않은 연결로는 읽고 쓰지 못하게 한다
resource "aws_s3_bucket_policy" "state" {
  bucket = aws_s3_bucket.state.id

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid       = "DenyInsecureTransport"
        Effect    = "Deny"
        Principal = "*"
        Action    = "s3:*"
        Resource = [
          aws_s3_bucket.state.arn,
          "${aws_s3_bucket.state.arn}/*",
        ]
        Condition = {
          Bool = { "aws:SecureTransport" = "false" }
        }
      },
    ]
  })

  depends_on = [aws_s3_bucket_public_access_block.state]
}

# 오래된 State 버전과 잠금 파일 잔여물이 쌓이지 않도록 이전 버전은 90일 뒤 지운다
resource "aws_s3_bucket_lifecycle_configuration" "state" {
  bucket = aws_s3_bucket.state.id

  rule {
    id     = "expire-noncurrent-state"
    status = "Enabled"

    filter {}

    noncurrent_version_expiration {
      noncurrent_days = 90
    }
  }

  depends_on = [aws_s3_bucket_versioning.state]
}

variable "region" {
  type    = string
  default = "ap-northeast-2"
}

output "state_bucket" {
  description = "envs/*/backend.hcl의 bucket 값"
  value       = aws_s3_bucket.state.bucket
}

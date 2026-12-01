# 업로드 파일 전송용 CloudFront.
# 기본 동작은 Signed URL 필수(비공개), profile/* 만 서명 없이 공개한다. 경로가 새로 생기면 기본으로 비공개가 된다.
# 버킷 정책은 이 모듈이 관리하지 않는다. 버킷 정책 리소스는 정책 전체를 덮어써 기존 설정을 지울 수 있어,
# output의 bucket_policy_statement를 확인한 뒤 기존 정책에 직접 추가한다

terraform {
  required_providers {
    aws = {
      source = "hashicorp/aws"
    }
  }
}

variable "name" {
  description = "리소스 이름 접두사"
  type        = string
}

variable "bucket_name" {
  description = "원본 S3 버킷 이름"
  type        = string
}

variable "public_key_pem" {
  description = "Signed URL 검증용 RSA 공개 키(PEM). 개인 키는 앱 시크릿으로만 둔다"
  type        = string
}

variable "public_path_patterns" {
  description = "서명 없이 공개할 경로"
  type        = list(string)
  default     = ["profile/*"]
}

data "aws_s3_bucket" "origin" {
  bucket = var.bucket_name
}

data "aws_cloudfront_cache_policy" "caching_optimized" {
  name = "Managed-CachingOptimized"
}

resource "aws_cloudfront_origin_access_control" "this" {
  name                              = "${var.name}-oac"
  origin_access_control_origin_type = "s3"
  signing_behavior                  = "always"
  signing_protocol                  = "sigv4"
}

resource "aws_cloudfront_public_key" "this" {
  name        = "${var.name}-signer"
  encoded_key = var.public_key_pem

  # 공개 키를 바꾸면 새로 만들고 키 그룹을 옮긴 뒤 이전 키를 지운다(앱의 key-pair-id도 함께 교체)
  lifecycle {
    create_before_destroy = true
  }
}

resource "aws_cloudfront_key_group" "this" {
  name  = "${var.name}-signers"
  items = [aws_cloudfront_public_key.this.id]
}

resource "aws_cloudfront_distribution" "this" {
  enabled     = true
  comment     = "${var.name} uploaded files"
  price_class = "PriceClass_200"

  origin {
    origin_id                = "s3"
    domain_name              = data.aws_s3_bucket.origin.bucket_regional_domain_name
    origin_access_control_id = aws_cloudfront_origin_access_control.this.id
  }

  # 업로드 키는 UUID라 같은 키의 내용이 바뀌지 않는다. 그래서 무효화 없이 오래 캐시한다.
  # CachingOptimized는 쿼리 문자열을 캐시 키에서 빼므로 서명(Expires, Signature)이 달라도 같은 캐시를 쓴다
  default_cache_behavior {
    target_origin_id       = "s3"
    viewer_protocol_policy = "redirect-to-https"
    allowed_methods        = ["GET", "HEAD"]
    cached_methods         = ["GET", "HEAD"]
    compress               = true
    cache_policy_id        = data.aws_cloudfront_cache_policy.caching_optimized.id
    trusted_key_groups     = [aws_cloudfront_key_group.this.id]
  }

  dynamic "ordered_cache_behavior" {
    for_each = var.public_path_patterns

    content {
      path_pattern           = ordered_cache_behavior.value
      target_origin_id       = "s3"
      viewer_protocol_policy = "redirect-to-https"
      allowed_methods        = ["GET", "HEAD"]
      cached_methods         = ["GET", "HEAD"]
      compress               = true
      cache_policy_id        = data.aws_cloudfront_cache_policy.caching_optimized.id
    }
  }

  restrictions {
    geo_restriction {
      restriction_type = "none"
    }
  }

  # 사용자 도메인(files.botem.me)은 DNS 위치가 정해지면 ACM(us-east-1)과 함께 추가한다
  viewer_certificate {
    cloudfront_default_certificate = true
  }
}

output "domain_name" {
  description = "앱 설정 CLOUDFRONT_DOMAIN 값"
  value       = aws_cloudfront_distribution.this.domain_name
}

output "key_pair_id" {
  description = "앱 설정 CLOUDFRONT_KEY_PAIR_ID 값"
  value       = aws_cloudfront_public_key.this.id
}

output "bucket_policy_statement" {
  description = "원본 버킷 정책에 추가할 문장 (CloudFront만 읽기 허용)"
  value = {
    Sid       = "AllowCloudFrontRead"
    Effect    = "Allow"
    Principal = { Service = "cloudfront.amazonaws.com" }
    Action    = "s3:GetObject"
    Resource  = "${data.aws_s3_bucket.origin.arn}/*"
    Condition = {
      StringEquals = { "AWS:SourceArn" = aws_cloudfront_distribution.this.arn }
    }
  }
}

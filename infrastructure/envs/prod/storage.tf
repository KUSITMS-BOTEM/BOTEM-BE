# 업로드 파일 버킷과 앱 이미지 저장소 (#328)

resource "aws_s3_bucket" "uploads" {
  bucket = "botem-images"

  lifecycle {
    prevent_destroy = true
  }
}

# 프로필·상품은 공개, 롤링페이퍼·선물 인증은 CloudFront Signed URL로만 읽는다(Phase 2, #325)
resource "aws_s3_bucket_policy" "uploads" {
  bucket = aws_s3_bucket.uploads.id

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid       = "PublicReadProfileImages"
        Effect    = "Allow"
        Principal = "*"
        Action    = "s3:GetObject"
        Resource  = "${aws_s3_bucket.uploads.arn}/profile/*"
      },
      {
        Sid       = "PublicReadProductImages"
        Effect    = "Allow"
        Principal = "*"
        Action    = "s3:GetObject"
        Resource  = "${aws_s3_bucket.uploads.arn}/product/*"
      },
      module.file_cdn.bucket_policy_statement,
    ]
  })
}

# 경로별 공개 정책을 쓰므로 정책 기반 공개는 허용하고 ACL 공개만 막는다
resource "aws_s3_bucket_public_access_block" "uploads" {
  bucket = aws_s3_bucket.uploads.id

  block_public_acls       = true
  ignore_public_acls      = true
  block_public_policy     = false
  restrict_public_buckets = false
}

resource "aws_s3_bucket_ownership_controls" "uploads" {
  bucket = aws_s3_bucket.uploads.id

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

# 브라우저가 Presigned URL로 직접 올린다
resource "aws_s3_bucket_cors_configuration" "uploads" {
  bucket = aws_s3_bucket.uploads.id

  cors_rule {
    allowed_headers = ["Content-Type", "If-None-Match"]
    allowed_methods = ["GET", "HEAD", "PUT"]
    allowed_origins = ["http://localhost:3000", "https://botem-fe.vercel.app", "https://botem.me", "https://botem.site"]
    expose_headers  = ["ETag"]
    max_age_seconds = 3000
  }
}

resource "aws_ecr_repository" "app" {
  name                 = "botem-be"
  image_tag_mutability = "MUTABLE"

  encryption_configuration {
    encryption_type = "AES256"
  }

  image_scanning_configuration {
    scan_on_push = false
  }

  lifecycle {
    prevent_destroy = true
  }
}

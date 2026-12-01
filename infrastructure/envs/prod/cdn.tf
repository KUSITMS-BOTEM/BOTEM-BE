# Phase 2: 업로드 파일 전송. 원본 버킷은 아직 Terraform이 관리하지 않아 이름으로만 참조한다(import는 Phase 5b)

variable "upload_bucket_name" {
  description = "업로드 파일 S3 버킷 이름 (운영 S3_BUCKET)"
  type        = string
}

variable "cloudfront_public_key_pem" {
  description = "CloudFront Signed URL 공개 키(PEM)"
  type        = string
}

module "file_cdn" {
  source = "../../modules/file-cdn"

  name           = "botem-prod-files"
  bucket_name    = var.upload_bucket_name
  public_key_pem = var.cloudfront_public_key_pem
}

output "file_cdn_domain" {
  value = module.file_cdn.domain_name
}

output "file_cdn_key_pair_id" {
  value = module.file_cdn.key_pair_id
}

output "file_cdn_bucket_policy_statement" {
  value = module.file_cdn.bucket_policy_statement
}

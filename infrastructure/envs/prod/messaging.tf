# Phase 4: Outbox 이벤트 큐. 앱 EC2 Role은 아직 Terraform이 관리하지 않아(import는 Phase 5b) 이름으로 정책만 붙인다

variable "app_role_name" {
  description = "운영 EC2 인스턴스 프로파일의 IAM Role 이름"
  type        = string
}

module "outbox_queue" {
  source = "../../modules/messaging"

  name = "botem-prod-outbox"
}

resource "aws_iam_role_policy_attachment" "app_outbox_queue" {
  role       = var.app_role_name
  policy_arn = module.outbox_queue.app_policy_arn
}

output "outbox_queue_url" {
  value = module.outbox_queue.queue_url
}

output "outbox_dlq_url" {
  value = module.outbox_queue.dlq_url
}

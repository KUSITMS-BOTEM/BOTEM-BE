# Outbox 이벤트 전달용 SQS Standard 큐와 DLQ.
# 메시지 본문은 이벤트 ID뿐이고, 처리 대상은 앱이 DB의 Outbox 행에서 읽는다

terraform {
  required_providers {
    aws = {
      source = "hashicorp/aws"
    }
  }
}

variable "name" {
  description = "큐 이름 접두사"
  type        = string
}

variable "visibility_timeout_seconds" {
  description = "처리 최대 시간의 약 6배. 처리 중 다른 소비자가 같은 메시지를 받지 않게 한다"
  type        = number
  default     = 180
}

variable "max_receive_count" {
  description = "이 횟수만큼 받고도 지워지지 않으면 DLQ로 옮긴다"
  type        = number
  default     = 5
}

locals {
  # 최대값(14일). 기본값 4일이면 소비자가 오래 멈췄을 때 메시지가 만료돼 DLQ로도 가지 않는다
  retention_seconds = 1209600
}

resource "aws_sqs_queue" "dlq" {
  name                      = "${var.name}-dlq"
  message_retention_seconds = local.retention_seconds
  sqs_managed_sse_enabled   = true
}

resource "aws_sqs_queue" "main" {
  name                       = var.name
  message_retention_seconds  = local.retention_seconds
  visibility_timeout_seconds = var.visibility_timeout_seconds
  receive_wait_time_seconds  = 20
  sqs_managed_sse_enabled    = true

  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.dlq.arn
    maxReceiveCount     = var.max_receive_count
  })
}

# DLQ에는 이 큐의 메시지만 들어오게 한다
resource "aws_sqs_queue_redrive_allow_policy" "dlq" {
  queue_url = aws_sqs_queue.dlq.id

  redrive_allow_policy = jsonencode({
    redrivePermission = "byQueue"
    sourceQueueArns   = [aws_sqs_queue.main.arn]
  })
}

# 앱이 쓰는 최소 권한. DLQ 재처리(redrive)는 운영자가 콘솔·CLI로 한다
resource "aws_iam_policy" "app" {
  name        = "${var.name}-app"
  description = "Outbox 큐 발행·수신·삭제"

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid    = "OutboxQueue"
        Effect = "Allow"
        Action = [
          "sqs:SendMessage",
          "sqs:ReceiveMessage",
          "sqs:DeleteMessage",
          "sqs:ChangeMessageVisibility",
          "sqs:GetQueueAttributes",
        ]
        Resource = aws_sqs_queue.main.arn
      },
    ]
  })
}

output "queue_url" {
  description = "앱 설정 OUTBOX_SQS_QUEUE_URL 값"
  value       = aws_sqs_queue.main.url
}

output "queue_arn" {
  value = aws_sqs_queue.main.arn
}

output "dlq_url" {
  value = aws_sqs_queue.dlq.url
}

output "app_policy_arn" {
  value = aws_iam_policy.app.arn
}

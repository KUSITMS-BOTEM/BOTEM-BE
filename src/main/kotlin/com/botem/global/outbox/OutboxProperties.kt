package com.botem.global.outbox

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties(prefix = "outbox")
data class OutboxProperties(
    val mode: OutboxDeliveryMode = OutboxDeliveryMode.DIRECT,
    // 테스트처럼 스케줄러가 끼어들면 안 되는 환경에서 끈다
    val relayEnabled: Boolean = true,
    val batchSize: Int = 50,
    val maxAttempts: Int = 5,
    val retryBaseDelay: Duration = Duration.ofSeconds(30),
    val retryMaxDelay: Duration = Duration.ofHours(1),
    // 발행 후 이 시간이 지나도 처리 완료가 아니면 다시 발행한다(큐에서 만료·유실된 메시지 복구)
    val republishAfter: Duration = Duration.ofHours(1),
    // 처리 완료 행 보관 기간. SQS 메시지 보존 기간(14일) 이상이어야 늦게 도착한 중복을 걸러낸다
    val completedRetention: Duration = Duration.ofDays(14),
    val sqs: Sqs = Sqs(),
) {
    init {
        if (mode == OutboxDeliveryMode.SQS) {
            require(!sqs.queueUrl.isNullOrBlank()) { "outbox.sqs.queue-url이 필요합니다" }
        }
    }

    data class Sqs(
        val queueUrl: String? = null,
        val region: String = "ap-northeast-2",
    )
}

enum class OutboxDeliveryMode {
    // 큐 없이 발행기가 직접 처리한다. 로컬·테스트, SQS 장애 시 대체 경로
    DIRECT,

    // SQS로 보내고 소비자가 받아 처리한다
    SQS,
}

package com.botem.global.outbox

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.SmartLifecycle
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sqs.SqsClient
import software.amazon.awssdk.services.sqs.model.Message
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequestEntry
import java.util.concurrent.atomic.AtomicBoolean

@Configuration
@ConditionalOnProperty(name = ["outbox.mode"], havingValue = "sqs")
class SqsOutboxConfig {

    // 자격 증명은 기본 체인(EC2 인스턴스 프로파일 등)에서 찾는다
    @Bean(destroyMethod = "close")
    fun sqsClient(properties: OutboxProperties): SqsClient =
        SqsClient.builder()
            .region(Region.of(properties.sqs.region))
            .build()
}

// 메시지 본문은 이벤트 ID뿐이다. 내용은 DB의 Outbox 행에서 읽어, 큐에 개인정보를 남기지 않는다
@Component
@ConditionalOnProperty(name = ["outbox.mode"], havingValue = "sqs")
class SqsOutboxPublisher(
    private val sqsClient: SqsClient,
    private val properties: OutboxProperties,
) {

    // 최대 10건을 한 번에 보내고, 실패한 항목의 이벤트 ID와 원인을 돌려준다
    fun publish(events: List<OutboxEvent>): Map<String, String> {
        require(events.size <= MAX_BATCH_SIZE) { "SQS 배치는 ${MAX_BATCH_SIZE}건까지입니다" }
        if (events.isEmpty()) {
            return emptyMap()
        }

        val entries = events.mapIndexed { index, event ->
            SendMessageBatchRequestEntry.builder()
                .id(index.toString())
                .messageBody(event.eventId)
                .build()
        }
        val response = sqsClient.sendMessageBatch { it.queueUrl(properties.sqs.queueUrl).entries(entries) }

        return response.failed().associate { failure ->
            events[failure.id().toInt()].eventId to "${failure.code()}: ${failure.message()}"
        }
    }

    companion object {
        const val MAX_BATCH_SIZE = 10
    }
}

// 큐를 long polling으로 받아 처리한다. 처리에 성공한 메시지만 지우고, 실패하면 남겨 가시성 타임아웃 뒤 다시 받는다.
// 같은 메시지가 maxReceiveCount를 넘게 실패하면 SQS가 DLQ로 옮긴다
@Component
@ConditionalOnProperty(name = ["outbox.mode"], havingValue = "sqs")
class SqsOutboxConsumer(
    private val sqsClient: SqsClient,
    private val outboxEventProcessor: OutboxEventProcessor,
    private val properties: OutboxProperties,
) : SmartLifecycle {

    private val log = LoggerFactory.getLogger(javaClass)
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    override fun start() {
        if (!properties.relayEnabled || !running.compareAndSet(false, true)) {
            return
        }
        worker = Thread.ofVirtual().name("outbox-sqs-consumer").start(::pollLoop)
    }

    // 종료 시 새로 받지 않고, 받은 메시지는 처리 중인 것까지만 끝낸다. 남은 메시지는 큐에 그대로 남아 다른 서버가 처리한다
    override fun stop() {
        running.set(false)
        worker?.join(STOP_TIMEOUT_MILLIS)
    }

    override fun isRunning(): Boolean = running.get()

    private fun pollLoop() {
        while (running.get()) {
            try {
                pollOnce()
            } catch (exception: SdkException) {
                log.warn("Outbox SQS 수신 실패", exception)
                Thread.sleep(RECEIVE_FAILURE_BACKOFF_MILLIS)
            }
        }
    }

    internal fun pollOnce() {
        sqsClient.receiveMessage {
            it.queueUrl(properties.sqs.queueUrl)
                .maxNumberOfMessages(MAX_MESSAGES)
                .waitTimeSeconds(WAIT_TIME_SECONDS)
        }.messages().forEach(::handle)
    }

    private fun handle(message: Message) {
        try {
            outboxEventProcessor.process(message.body())
            sqsClient.deleteMessage { it.queueUrl(properties.sqs.queueUrl).receiptHandle(message.receiptHandle()) }
        } catch (exception: RuntimeException) {
            log.warn("Outbox SQS 메시지 처리 실패. 가시성 타임아웃 뒤 다시 받는다. eventId={}", message.body(), exception)
        }
    }

    companion object {
        private const val MAX_MESSAGES = 10
        private const val WAIT_TIME_SECONDS = 20
        private const val STOP_TIMEOUT_MILLIS = 25_000L
        private const val RECEIVE_FAILURE_BACKOFF_MILLIS = 5_000L
    }
}

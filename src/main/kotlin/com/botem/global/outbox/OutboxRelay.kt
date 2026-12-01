package com.botem.global.outbox

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.LocalDateTime

// 발행할 이벤트를 주기적으로 꺼내 전달한다.
// SQS 모드는 큐로 보내고 소비자가 처리하며, DIRECT 모드는 잠금을 푼 뒤 이 서버가 바로 처리한다
@Component
class OutboxRelay(
    private val outboxEventRepository: OutboxEventRepository,
    private val outboxEventProcessor: OutboxEventProcessor,
    private val sqsOutboxPublisher: SqsOutboxPublisher?,
    private val properties: OutboxProperties,
    private val transactionTemplate: TransactionTemplate,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${outbox.poll-interval:5s}")
    fun relayScheduled() {
        if (properties.relayEnabled) {
            relay()
        }
    }

    // 처리 완료된 행은 보관 기간이 지나면 지운다. 실패·대기 행은 사람이 확인할 때까지 남긴다
    @Scheduled(cron = "\${outbox.cleanup-cron:0 30 4 * * *}")
    fun cleanupScheduled() {
        if (properties.relayEnabled) {
            cleanup()
        }
    }

    fun cleanup() {
        transactionTemplate.executeWithoutResult {
            outboxEventRepository.deleteCompletedBefore(LocalDateTime.now(clock).minus(properties.completedRetention))
        }
    }

    fun relay() {
        val published = transactionTemplate.execute { publishDueEvents() }.orEmpty()

        if (properties.mode == OutboxDeliveryMode.DIRECT) {
            published.forEach(::processDirectly)
        }
    }

    // 잠근 행은 이 트랜잭션이 끝날 때까지 다른 서버가 가져가지 않는다. SQS 전송은 한 번에 10건까지라 나눠 보낸다
    private fun publishDueEvents(): List<String> {
        val now = LocalDateTime.now(clock)
        val events = outboxEventRepository.lockDueEvents(now, now.minus(properties.republishAfter), properties.batchSize)

        return events.chunked(SQS_BATCH_LIMIT).flatMap { chunk ->
            chunk.forEach(OutboxEvent::startAttempt)
            val failures = publish(chunk)
            chunk.forEach { event ->
                val error = failures[event.eventId]
                if (error == null) {
                    event.markPublished(now)
                } else {
                    markFailed(event, "발행 실패: $error", now)
                }
            }
            meterRegistry.counter("outbox.publish", "result", "success").increment((chunk.size - failures.size).toDouble())
            meterRegistry.counter("outbox.publish", "result", "failure").increment(failures.size.toDouble())
            chunk.filter { it.eventId !in failures }.map(OutboxEvent::eventId)
        }
    }

    // 실패한 이벤트 ID와 원인을 돌려준다
    private fun publish(chunk: List<OutboxEvent>): Map<String, String> {
        if (properties.mode == OutboxDeliveryMode.DIRECT) {
            return emptyMap()
        }
        val publisher = checkNotNull(sqsOutboxPublisher) { "SQS 모드인데 발행기가 없습니다" }
        return try {
            publisher.publish(chunk)
        } catch (exception: RuntimeException) {
            log.warn("Outbox SQS 발행 요청 실패. count={}", chunk.size, exception)
            chunk.associate { it.eventId to (exception.message ?: exception.javaClass.simpleName) }
        }
    }

    private fun processDirectly(eventId: String) {
        try {
            outboxEventProcessor.process(eventId)
        } catch (exception: RuntimeException) {
            log.warn("Outbox 이벤트 처리 실패. eventId={}", eventId, exception)
            transactionTemplate.executeWithoutResult {
                outboxEventRepository.findByEventId(eventId)?.let { event ->
                    markFailed(event, "처리 실패: ${exception.message ?: exception.javaClass.simpleName}", LocalDateTime.now(clock))
                }
            }
        }
    }

    private fun markFailed(event: OutboxEvent, error: String, now: LocalDateTime) {
        event.markFailed(error, now, properties.maxAttempts, properties.retryBaseDelay, properties.retryMaxDelay)
        if (event.status == OutboxEventStatus.FAILED) {
            // 재시도를 다 쓴 작업은 사람이 확인해야 하므로 에러 로그(Sentry·Discord)로 남긴다
            log.error("Outbox 이벤트가 재시도를 모두 실패했습니다. eventId={}, type={}, aggregateId={}, error={}",
                event.eventId, event.eventType, event.aggregateId, error)
        }
    }

    companion object {
        private const val SQS_BATCH_LIMIT = 10
    }
}

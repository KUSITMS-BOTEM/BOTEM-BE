package com.botem.global.outbox

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.LocalDateTime

// 도메인별 후속 작업. 같은 이벤트가 여러 번 전달될 수 있으므로(At-least-once) 여러 번 실행해도 결과가 같아야 한다
interface OutboxEventHandler {
    val eventType: OutboxEventType

    fun handle(aggregateId: Long)
}

// 전달받은 이벤트를 처리하고 완료로 표시한다. 이미 완료된 이벤트는 다시 처리하지 않는다(멱등 처리)
@Component
class OutboxEventProcessor(
    handlers: List<OutboxEventHandler>,
    private val outboxEventRepository: OutboxEventRepository,
    private val transactionTemplate: TransactionTemplate,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {

    private val handlersByType = handlers.associateBy { it.eventType }

    // 외부 호출(S3 등)은 DB 트랜잭션 밖에서 하고, 성공한 뒤에만 완료로 표시한다. 실패하면 예외를 그대로 던진다
    fun process(eventId: String) {
        val event = outboxEventRepository.findByEventId(eventId)
        if (event == null || event.status == OutboxEventStatus.COMPLETED) {
            meterRegistry.counter("outbox.process", "result", "skipped").increment()
            return
        }

        val handler = handlersByType[event.eventType]
            ?: error("처리기가 없는 Outbox 이벤트 유형입니다: ${event.eventType}")
        try {
            handler.handle(event.aggregateId)
        } catch (exception: RuntimeException) {
            meterRegistry.counter("outbox.process", "result", "failure").increment()
            throw exception
        }

        transactionTemplate.executeWithoutResult {
            outboxEventRepository.markCompleted(eventId, LocalDateTime.now(clock))
        }
        meterRegistry.counter("outbox.process", "result", "success").increment()
    }
}

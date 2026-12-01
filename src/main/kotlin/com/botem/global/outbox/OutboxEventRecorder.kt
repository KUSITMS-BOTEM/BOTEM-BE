package com.botem.global.outbox

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDateTime
import java.util.UUID

// 비즈니스 트랜잭션 안에서만 기록해, 비즈니스 변경이 롤백되면 후속 작업도 함께 사라지게 한다
@Component
class OutboxEventRecorder(
    private val outboxEventRepository: OutboxEventRepository,
    private val clock: Clock,
) {

    @Transactional(propagation = Propagation.MANDATORY)
    fun record(eventType: OutboxEventType, aggregateId: Long) {
        outboxEventRepository.save(
            OutboxEvent(
                eventId = UUID.randomUUID().toString(),
                eventType = eventType,
                aggregateId = aggregateId,
                nextAttemptAt = LocalDateTime.now(clock),
            ),
        )
    }
}

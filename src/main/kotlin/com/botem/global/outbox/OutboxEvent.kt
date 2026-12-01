package com.botem.global.outbox

import com.botem.global.entity.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.Duration
import java.time.LocalDateTime

// 비즈니스 변경과 같은 트랜잭션에 저장해, 커밋됐다면 후속 작업이 반드시 남게 한다.
// 상태: PENDING(발행 대기) → PUBLISHED(전달됨, 처리 대기) → COMPLETED(처리 완료). 재시도를 다 쓰면 FAILED
@Entity
@Table(
    name = "outbox_events",
    uniqueConstraints = [UniqueConstraint(name = "uk_outbox_events_event_id", columnNames = ["event_id"])],
    indexes = [
        Index(name = "idx_outbox_events_status_next_attempt", columnList = "status, next_attempt_at"),
        Index(name = "idx_outbox_events_status_published", columnList = "status, published_at"),
        Index(name = "idx_outbox_events_status_completed", columnList = "status, completed_at"),
    ],
)
class OutboxEvent(
    @Column(nullable = false, updatable = false, length = 36)
    val eventId: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 50)
    val eventType: OutboxEventType,

    @Column(nullable = false, updatable = false)
    val aggregateId: Long,

    nextAttemptAt: LocalDateTime,
) : BaseEntity() {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: OutboxEventStatus = OutboxEventStatus.PENDING
        protected set

    @Column(nullable = false)
    var attemptCount: Int = 0
        protected set

    @Column(nullable = false)
    var nextAttemptAt: LocalDateTime = nextAttemptAt
        protected set

    @Column(length = LAST_ERROR_MAX_LENGTH)
    var lastError: String? = null
        protected set

    var publishedAt: LocalDateTime? = null
        protected set

    var completedAt: LocalDateTime? = null
        protected set

    // 발행할 때마다 센다. 처리되지 않아 다시 발행하는 경우도 시도로 세어 무한 재발행을 막는다
    fun startAttempt() {
        attemptCount += 1
    }

    fun markPublished(now: LocalDateTime) {
        status = OutboxEventStatus.PUBLISHED
        publishedAt = now
        lastError = null
    }

    // 발행이나 처리에 실패하면 지수 백오프로 다시 시도하고, 최대 횟수를 넘으면 FAILED로 멈춘다
    fun markFailed(error: String, now: LocalDateTime, maxAttempts: Int, baseDelay: Duration, maxDelay: Duration) {
        lastError = error.take(LAST_ERROR_MAX_LENGTH)
        if (attemptCount >= maxAttempts) {
            status = OutboxEventStatus.FAILED
            return
        }
        status = OutboxEventStatus.PENDING
        val delay = baseDelay.multipliedBy(1L shl (attemptCount - 1).coerceIn(0, 20))
        nextAttemptAt = now.plus(if (delay > maxDelay) maxDelay else delay)
    }

    companion object {
        const val LAST_ERROR_MAX_LENGTH = 500
    }
}

enum class OutboxEventStatus {
    PENDING,
    PUBLISHED,
    COMPLETED,
    FAILED,
}

enum class OutboxEventType {
    // 탈퇴 회원의 프로필 이미지 S3 정리
    USER_WITHDRAWN,
}

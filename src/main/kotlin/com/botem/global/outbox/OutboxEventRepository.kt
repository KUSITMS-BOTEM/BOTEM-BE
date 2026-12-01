package com.botem.global.outbox

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDateTime

interface OutboxEventRepository : JpaRepository<OutboxEvent, Long> {

    // 서버가 여러 대(Blue/Green 겹침 포함)여도 같은 행을 두 번 발행하지 않도록, 잠긴 행은 건너뛰고 나눠 가진다
    @Query(
        value = """
            SELECT * FROM outbox_events
            WHERE (status = 'PENDING' AND next_attempt_at <= :now)
               OR (status = 'PUBLISHED' AND published_at <= :staleBefore)
            ORDER BY id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
        """,
        nativeQuery = true,
    )
    fun lockDueEvents(
        @Param("now") now: LocalDateTime,
        @Param("staleBefore") staleBefore: LocalDateTime,
        @Param("limit") limit: Int,
    ): List<OutboxEvent>

    fun findByEventId(eventId: String): OutboxEvent?

    // 같은 이벤트가 중복 전달돼 동시에 처리돼도 완료 표시는 한 번만 의미가 있다
    @Modifying
    @Query(
        """
        UPDATE OutboxEvent event
        SET event.status = com.botem.global.outbox.OutboxEventStatus.COMPLETED, event.completedAt = :now
        WHERE event.eventId = :eventId AND event.status <> com.botem.global.outbox.OutboxEventStatus.COMPLETED
        """,
    )
    fun markCompleted(@Param("eventId") eventId: String, @Param("now") now: LocalDateTime): Int

    @Modifying
    @Query(
        """
        DELETE FROM OutboxEvent event
        WHERE event.status = com.botem.global.outbox.OutboxEventStatus.COMPLETED AND event.completedAt < :before
        """,
    )
    fun deleteCompletedBefore(@Param("before") before: LocalDateTime): Int
}

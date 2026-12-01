package com.botem.global.outbox

import com.botem.global.config.JpaAuditingConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyList
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertNull

// 커밋·롤백과 행 잠금이 실제로 일어나도록 테스트 트랜잭션 없이 실행한다
@DataJpaTest
@Import(JpaAuditingConfig::class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class OutboxRelayTest {

    @Autowired
    private lateinit var outboxEventRepository: OutboxEventRepository

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    private val clock = MutableClock(Instant.parse("2026-12-02T03:00:00Z"))
    private val handler = RecordingHandler()

    @AfterEach
    fun cleanUp() {
        outboxEventRepository.deleteAll()
    }

    @Test
    fun `호출한 쪽 트랜잭션이 커밋되면 발행 대기 상태로 남는다`() {
        transactionTemplate.executeWithoutResult { recorder().record(OutboxEventType.USER_WITHDRAWN, 1L) }

        val event = outboxEventRepository.findAll().single()
        assertEquals(OutboxEventStatus.PENDING, event.status)
        assertEquals(now(), event.nextAttemptAt)
    }

    @Test
    fun `호출한 쪽 트랜잭션이 롤백되면 이벤트도 남지 않는다`() {
        runCatching {
            transactionTemplate.executeWithoutResult {
                recorder().record(OutboxEventType.USER_WITHDRAWN, 1L)
                error("탈퇴 실패")
            }
        }

        assertEquals(0, outboxEventRepository.count())
    }

    @Test
    fun `DIRECT 모드는 발행 후 바로 처리하고 완료로 표시한다`() {
        val eventId = record(aggregateId = 7L)

        relay(directProperties()).relay()

        assertEquals(listOf(7L), handler.handled)
        val event = event(eventId)
        assertEquals(OutboxEventStatus.COMPLETED, event.status)
        assertEquals(1, event.attemptCount)
    }

    @Test
    fun `처리에 실패하면 백오프 후 다시 시도하고 기한 전에는 다시 처리하지 않는다`() {
        val eventId = record(aggregateId = 7L)
        handler.failuresLeft = 1

        relay(directProperties()).relay()

        val failed = event(eventId)
        assertEquals(OutboxEventStatus.PENDING, failed.status)
        assertEquals(now().plusSeconds(30), failed.nextAttemptAt)
        assertEquals("처리 실패: S3 장애", failed.lastError)

        relay(directProperties()).relay()
        assertEquals(1, handler.attempts)

        clock.advance(Duration.ofSeconds(30))
        relay(directProperties()).relay()
        assertEquals(OutboxEventStatus.COMPLETED, event(eventId).status)
        assertEquals(2, event(eventId).attemptCount)
    }

    @Test
    fun `재시도를 모두 실패하면 FAILED로 멈춘다`() {
        val eventId = record(aggregateId = 7L)
        handler.failuresLeft = Int.MAX_VALUE
        val properties = directProperties().copy(maxAttempts = 2)

        relay(properties).relay()
        clock.advance(Duration.ofHours(1))
        relay(properties).relay()
        clock.advance(Duration.ofHours(1))
        relay(properties).relay()

        assertEquals(OutboxEventStatus.FAILED, event(eventId).status)
        assertEquals(2, handler.attempts)
    }

    @Test
    fun `이미 완료된 이벤트가 다시 전달되면 처리하지 않는다`() {
        val eventId = record(aggregateId = 7L)
        relay(directProperties()).relay()

        processor().process(eventId)
        processor().process("없는-이벤트")

        assertEquals(1, handler.attempts)
    }

    @Test
    fun `SQS 모드는 10건씩 나눠 보내고 성공한 이벤트만 발행 완료로 표시한다`() {
        val eventIds = (1L..12L).map { record(aggregateId = it) }
        val failedEventId = eventIds[3]
        val publisher = mock(SqsOutboxPublisher::class.java)
        given(publisher.publish(anyList())).willAnswer { invocation ->
            val chunk = invocation.getArgument<List<OutboxEvent>>(0)
            chunk.filter { it.eventId == failedEventId }.associate { it.eventId to "InternalError: 일시 장애" }
        }

        relay(sqsProperties(), publisher).relay()

        verify(publisher, times(2)).publish(anyList())
        assertEquals(emptyList(), handler.handled)
        assertEquals(OutboxEventStatus.PENDING, event(failedEventId).status)
        assertEquals("발행 실패: InternalError: 일시 장애", event(failedEventId).lastError)
        assertEquals(11, eventIds.count { event(it).status == OutboxEventStatus.PUBLISHED })
    }

    @Test
    fun `발행 후 오래 처리되지 않은 이벤트는 다시 발행한다`() {
        val eventId = record(aggregateId = 7L)
        val publisher = mock(SqsOutboxPublisher::class.java)
        given(publisher.publish(anyList())).willReturn(emptyMap())
        relay(sqsProperties(), publisher).relay()

        clock.advance(Duration.ofMinutes(59))
        relay(sqsProperties(), publisher).relay()
        assertEquals(1, event(eventId).attemptCount)

        clock.advance(Duration.ofMinutes(1))
        relay(sqsProperties(), publisher).relay()
        assertEquals(2, event(eventId).attemptCount)
        verify(publisher, times(2)).publish(anyList())
    }

    @Test
    fun `보관 기간이 지난 완료 이벤트만 지운다`() {
        val completed = record(aggregateId = 1L)
        relay(directProperties()).relay()
        handler.failuresLeft = Int.MAX_VALUE
        val failed = record(aggregateId = 2L)
        relay(directProperties().copy(maxAttempts = 1)).relay()

        clock.advance(Duration.ofDays(14).plusSeconds(1))
        relay(directProperties()).cleanup()

        assertNull(outboxEventRepository.findByEventId(completed))
        assertEquals(OutboxEventStatus.FAILED, event(failed).status)
    }

    private fun record(aggregateId: Long): String =
        transactionTemplate.execute {
            recorder().record(OutboxEventType.USER_WITHDRAWN, aggregateId)
            outboxEventRepository.findAll().maxBy { it.id }.eventId
        }!!

    private fun event(eventId: String): OutboxEvent = outboxEventRepository.findByEventId(eventId)!!

    private fun now(): LocalDateTime = LocalDateTime.now(clock)

    private fun recorder() = OutboxEventRecorder(outboxEventRepository, clock)

    private fun processor() =
        OutboxEventProcessor(listOf(handler), outboxEventRepository, transactionTemplate, SimpleMeterRegistry(), clock)

    private fun relay(properties: OutboxProperties, publisher: SqsOutboxPublisher? = null) =
        OutboxRelay(outboxEventRepository, processor(), publisher, properties, transactionTemplate, SimpleMeterRegistry(), clock)

    private fun directProperties() = OutboxProperties(mode = OutboxDeliveryMode.DIRECT)

    private fun sqsProperties() =
        OutboxProperties(mode = OutboxDeliveryMode.SQS, sqs = OutboxProperties.Sqs(queueUrl = "https://sqs.test/queue"))

    private class RecordingHandler : OutboxEventHandler {
        override val eventType = OutboxEventType.USER_WITHDRAWN
        val handled = mutableListOf<Long>()
        var attempts = 0
        var failuresLeft = 0

        override fun handle(aggregateId: Long) {
            attempts += 1
            if (failuresLeft > 0) {
                failuresLeft -= 1
                throw IllegalStateException("S3 장애")
            }
            handled += aggregateId
        }
    }

    private class MutableClock(private var instant: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.ofHours(9)
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = instant

        fun advance(duration: Duration) {
            instant = instant.plus(duration)
        }
    }
}

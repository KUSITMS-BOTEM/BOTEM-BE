package com.botem.global.outbox

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import com.botem.domain.user.service.ProfileImageService
import com.botem.domain.user.service.UserWithdrawnOutboxHandler
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.services.sqs.SqsClient
import software.amazon.awssdk.services.sqs.model.BatchResultErrorEntry
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest
import software.amazon.awssdk.services.sqs.model.Message
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequest
import software.amazon.awssdk.services.sqs.model.SendMessageBatchResponse
import java.time.LocalDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SqsOutboxTest {

    private val sqsClient = mock(SqsClient::class.java)
    private val processor = mock(OutboxEventProcessor::class.java)
    private val properties = OutboxProperties(mode = OutboxDeliveryMode.SQS, sqs = OutboxProperties.Sqs(queueUrl = QUEUE_URL))

    @Test
    fun `이벤트 ID만 본문으로 보내고 실패한 항목을 이벤트 ID로 돌려준다`() {
        val events = listOf(event("a"), event("b"), event("c"))
        given(sqsClient.sendMessageBatch(any<Consumer<SendMessageBatchRequest.Builder>>())).willReturn(
            SendMessageBatchResponse.builder()
                .failed(BatchResultErrorEntry.builder().id("1").code("InternalError").message("일시 장애").senderFault(false).build())
                .build(),
        )

        val failures = SqsOutboxPublisher(sqsClient, properties).publish(events)

        assertEquals(mapOf("b" to "InternalError: 일시 장애"), failures)
        val captor = ArgumentCaptor.forClass(Consumer::class.java) as ArgumentCaptor<Consumer<SendMessageBatchRequest.Builder>>
        verify(sqsClient).sendMessageBatch(captor.capture())
        val request = SendMessageBatchRequest.builder().also { captor.value.accept(it) }.build()
        assertEquals(QUEUE_URL, request.queueUrl())
        assertEquals(listOf("a", "b", "c"), request.entries().map { it.messageBody() })
    }

    @Test
    fun `한 번에 10건을 넘겨 보내지 않는다`() {
        assertThrows<IllegalArgumentException> {
            SqsOutboxPublisher(sqsClient, properties).publish((1..11).map { event("e$it") })
        }
    }

    @Test
    fun `처리에 성공한 메시지만 지우고 실패한 메시지는 남겨 다시 받게 한다`() {
        given(sqsClient.receiveMessage(any<Consumer<ReceiveMessageRequest.Builder>>())).willReturn(
            ReceiveMessageResponse.builder()
                .messages(message("ok", "handle-ok"), message("fail", "handle-fail"))
                .build(),
        )
        willThrow(IllegalStateException("S3 장애")).given(processor).process("fail")

        SqsOutboxConsumer(sqsClient, processor, properties).pollOnce()

        verify(processor).process("ok")
        val captor = ArgumentCaptor.forClass(Consumer::class.java) as ArgumentCaptor<Consumer<DeleteMessageRequest.Builder>>
        verify(sqsClient).deleteMessage(captor.capture())
        val deleted = DeleteMessageRequest.builder().also { captor.value.accept(it) }.build()
        assertEquals("handle-ok", deleted.receiptHandle())
    }

    @Test
    fun `받은 메시지가 없으면 처리하지 않는다`() {
        given(sqsClient.receiveMessage(any<Consumer<ReceiveMessageRequest.Builder>>()))
            .willReturn(ReceiveMessageResponse.builder().build())

        SqsOutboxConsumer(sqsClient, processor, properties).pollOnce()

        verify(processor, never()).process(anyString())
    }

    @Test
    fun `보낼 이벤트가 없으면 SQS를 호출하지 않는다`() {
        assertEquals(emptyMap(), SqsOutboxPublisher(sqsClient, properties).publish(emptyList()))

        verify(sqsClient, never()).sendMessageBatch(any<Consumer<SendMessageBatchRequest.Builder>>())
    }

    @Test
    fun `소비자는 시작하면 큐를 받기 시작하고 종료하면 멈춘다`() {
        val received = CountDownLatch(1)
        given(sqsClient.receiveMessage(any<Consumer<ReceiveMessageRequest.Builder>>())).willAnswer {
            received.countDown()
            ReceiveMessageResponse.builder().build()
        }
        val consumer = SqsOutboxConsumer(sqsClient, processor, properties)

        consumer.start()
        assertTrue(received.await(5, TimeUnit.SECONDS))
        assertTrue(consumer.isRunning)

        consumer.stop()
        assertFalse(consumer.isRunning)
    }

    @Test
    fun `수신이 실패해도 소비자가 멈추지 않고 다시 시도한다`() {
        val attempts = CountDownLatch(2)
        given(sqsClient.receiveMessage(any<Consumer<ReceiveMessageRequest.Builder>>())).willAnswer {
            attempts.countDown()
            if (attempts.count == 1L) throw SdkClientException.create("일시 장애")
            ReceiveMessageResponse.builder().build()
        }
        val consumer = SqsOutboxConsumer(sqsClient, processor, properties.copy())

        consumer.start()
        assertTrue(attempts.await(10, TimeUnit.SECONDS))
        consumer.stop()
    }

    @Test
    fun `스케줄러가 꺼진 환경에서는 소비자를 시작하지 않는다`() {
        val consumer = SqsOutboxConsumer(sqsClient, processor, properties.copy(relayEnabled = false))

        consumer.start()

        assertFalse(consumer.isRunning)
        verify(sqsClient, never()).receiveMessage(any<Consumer<ReceiveMessageRequest.Builder>>())
    }

    @Test
    fun `탈퇴 이벤트 처리기는 회원 프로필 이미지 삭제를 맡긴다`() {
        val profileImageService = mock(ProfileImageService::class.java)

        UserWithdrawnOutboxHandler(profileImageService).handle(7L)

        verify(profileImageService).deleteAllImages(7L)
    }

    private fun event(eventId: String) =
        OutboxEvent(eventId, OutboxEventType.USER_WITHDRAWN, 1L, LocalDateTime.of(2026, 12, 2, 12, 0))

    private fun message(body: String, receiptHandle: String) =
        Message.builder().body(body).receiptHandle(receiptHandle).build()

    companion object {
        private const val QUEUE_URL = "https://sqs.ap-northeast-2.amazonaws.com/000000000000/botem-outbox"
    }
}

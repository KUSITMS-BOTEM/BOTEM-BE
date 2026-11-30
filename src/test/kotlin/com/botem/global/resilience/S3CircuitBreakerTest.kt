package com.botem.global.resilience

import io.github.resilience4j.circuitbreaker.CallNotPermittedException
import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import org.junit.jupiter.api.Test
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.services.s3.model.S3Exception
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class S3CircuitBreakerTest {

    private val circuitBreakerRegistry = CircuitBreakerRegistry.ofDefaults()
    private val circuitBreaker = S3CircuitBreaker(circuitBreakerRegistry)
    private val failurePredicate = S3CircuitBreakerFailurePredicate()

    @Test
    fun `S3 4xx는 회로 실패율에 포함하지 않는다`() {
        assertFalse(failurePredicate.test(S3Exception.builder().statusCode(404).build()))
        assertFalse(failurePredicate.test(S3Exception.builder().statusCode(403).build()))
    }

    @Test
    fun `S3 5xx와 네트워크 오류는 회로 실패율에 포함한다`() {
        assertTrue(failurePredicate.test(S3Exception.builder().statusCode(500).build()))
        assertTrue(failurePredicate.test(SdkClientException.create("connection timeout")))
    }

    @Test
    fun `회로가 열리면 S3 호출을 시작하지 않는다`() {
        circuitBreakerRegistry.circuitBreaker("s3").transitionToOpenState()

        assertFailsWith<CallNotPermittedException> {
            circuitBreaker.execute { error("S3 호출은 실행되면 안 됩니다") }
        }
    }

    @Test
    fun `느린 S3 호출이 임계치를 넘으면 회로를 연다`() {
        val slowCallRegistry = CircuitBreakerRegistry.of(
            CircuitBreakerConfig.custom()
                .slidingWindowSize(2)
                .minimumNumberOfCalls(2)
                .slowCallDurationThreshold(Duration.ofMillis(1))
                .slowCallRateThreshold(50F)
                .build(),
        )
        val slowCallCircuitBreaker = S3CircuitBreaker(slowCallRegistry)

        repeat(2) {
            slowCallCircuitBreaker.execute {
                Thread.sleep(10)
            }
        }

        assertEquals(CircuitBreaker.State.OPEN, slowCallRegistry.circuitBreaker("s3").state)
    }
}

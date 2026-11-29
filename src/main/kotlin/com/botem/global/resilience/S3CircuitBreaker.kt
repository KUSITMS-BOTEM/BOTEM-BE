package com.botem.global.resilience

import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import java.util.function.Predicate
import software.amazon.awssdk.services.s3.model.S3Exception

class S3CircuitBreakerFailurePredicate : Predicate<Throwable> {

    // 업로드 전 HEAD의 404나 잘못된 요청 같은 4xx는 서비스 장애가 아니므로 회로 실패율에 넣지 않는다.
    override fun test(exception: Throwable): Boolean =
        exception !is S3Exception || exception.statusCode() !in CLIENT_ERROR_STATUS_RANGE

    companion object {
        private val CLIENT_ERROR_STATUS_RANGE = 400..499
    }
}

class S3CircuitBreaker(
    circuitBreakerRegistry: CircuitBreakerRegistry,
) {

    private val circuitBreaker = circuitBreakerRegistry.circuitBreaker(S3_CIRCUIT_BREAKER)

    fun <T> execute(request: () -> T): T =
        circuitBreaker.executeSupplier { request() }

    companion object {
        private const val S3_CIRCUIT_BREAKER = "s3"
    }
}

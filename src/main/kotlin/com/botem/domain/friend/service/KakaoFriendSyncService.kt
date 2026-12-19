package com.botem.domain.friend.service

import com.botem.domain.auth.client.KakaoOAuthClient
import com.botem.domain.friend.dto.request.KakaoFriendSyncRequest
import com.botem.domain.friend.dto.response.KakaoFriendSyncResponse
import com.botem.global.exception.BusinessException
import io.micrometer.core.instrument.MeterRegistry
import java.time.Clock
import java.time.LocalDateTime
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.stereotype.Service

@Service
class KakaoFriendSyncService(
    private val kakaoOAuthClient: KakaoOAuthClient,
    private val friendService: FriendService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    // 카카오 호출은 DB 트랜잭션을 열기 전에 끝내 외부 지연 동안 DB 커넥션을 점유하지 않는다.
    fun sync(userId: Long, request: KakaoFriendSyncRequest): KakaoFriendSyncResponse =
        try {
            val kakaoProfile = kakaoOAuthClient.getFriendSyncProfile(request.code, request.redirectUri)
            val syncedAt = LocalDateTime.now(clock)
            val result = friendService.syncKakaoFriends(
                userId = userId,
                expectedKakaoId = kakaoProfile.kakaoId,
                friendKakaoIds = kakaoProfile.friendKakaoIds,
                syncedAt = syncedAt,
            )
            meterRegistry.counter(METRIC_NAME, "result", "success").increment()
            log.info(
                "Kakao friend sync completed: requestId={}, userId={}, kakaoFriendCount={}, activeBotemMemberCount={}, alreadyConnectedCount={}, excludedByRemovalCount={}, newlyConnectedCount={}",
                requestId(),
                userId,
                result.kakaoFriendCount,
                result.activeBotemMemberCount,
                result.alreadyConnectedCount,
                result.excludedByRemovalCount,
                result.newlyConnectedCount,
            )

            KakaoFriendSyncResponse.from(result, syncedAt)
        } catch (exception: BusinessException) {
            meterRegistry.counter(METRIC_NAME, "result", "failure").increment()
            log.warn(
                "Kakao friend sync failed: requestId={}, userId={}, failureCode={}",
                requestId(),
                userId,
                exception.errorCode.code,
            )
            throw exception
        } catch (exception: RuntimeException) {
            meterRegistry.counter(METRIC_NAME, "result", "failure").increment()
            log.error(
                "Kakao friend sync failed unexpectedly: requestId={}, userId={}, failureType={}",
                requestId(),
                userId,
                exception.javaClass.simpleName,
            )
            throw exception
        }

    private fun requestId(): String = MDC.get("requestId") ?: "unknown"

    companion object {
        private const val METRIC_NAME = "kakao.friend.sync"
    }
}

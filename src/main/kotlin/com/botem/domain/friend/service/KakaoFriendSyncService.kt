package com.botem.domain.friend.service

import com.botem.domain.auth.client.KakaoOAuthClient
import com.botem.domain.friend.dto.request.KakaoFriendSyncRequest
import com.botem.domain.friend.dto.response.KakaoFriendSyncResponse
import com.botem.domain.user.repository.UserRepository
import com.botem.domain.user.exception.UserErrorCode
import com.botem.global.exception.BusinessException
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.stereotype.Service

@Service
class KakaoFriendSyncService(
    private val kakaoOAuthClient: KakaoOAuthClient,
    private val friendService: FriendService,
    private val meterRegistry: MeterRegistry,
    private val userRepository: UserRepository,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    // 카카오 호출은 DB 트랜잭션을 열기 전에 끝내 외부 지연 동안 DB 커넥션을 점유하지 않는다.
    fun sync(userId: Long, request: KakaoFriendSyncRequest): KakaoFriendSyncResponse =
        try {
            val expectedKakaoId = userRepository.findKakaoIdById(userId)
                ?: throw BusinessException(UserErrorCode.USER_NOT_FOUND)
            val kakaoProfile = kakaoOAuthClient.getFriendSyncProfile(request.code, request.redirectUri, expectedKakaoId)
            val result = friendService.syncKakaoFriends(
                userId = userId,
                expectedKakaoId = kakaoProfile.kakaoId,
                friendKakaoIds = kakaoProfile.friendKakaoIds,
            )
            meterRegistry.counter(METRIC_NAME, "result", "success").increment()
            log.info(
                "Kakao friend sync completed: requestId={}, kakaoFriendCount={}, activeBotemMemberCount={}, alreadyConnectedCount={}, excludedByRemovalCount={}, newlyConnectedCount={}",
                requestId(),
                result.kakaoFriendCount,
                result.activeBotemMemberCount,
                result.alreadyConnectedCount,
                result.excludedByRemovalCount,
                result.newlyConnectedCount,
            )

            KakaoFriendSyncResponse.from(result, requireNotNull(result.syncedAt))
        } catch (exception: BusinessException) {
            meterRegistry.counter(METRIC_NAME, "result", "failure").increment()
            log.warn(
                "Kakao friend sync failed: requestId={}, failureCode={}",
                requestId(),
                exception.errorCode.code,
            )
            throw exception
        } catch (exception: RuntimeException) {
            meterRegistry.counter(METRIC_NAME, "result", "failure").increment()
            log.error(
                "Kakao friend sync failed unexpectedly: requestId={}, failureType={}",
                requestId(),
                exception.javaClass.simpleName,
            )
            throw exception
        }

    private fun requestId(): String = MDC.get("requestId") ?: "unknown"

    companion object {
        private const val METRIC_NAME = "kakao.friend.sync"
    }
}

package com.botem.domain.friend.service

import com.botem.domain.auth.client.KakaoFriendSyncProfile
import com.botem.domain.auth.client.KakaoOAuthClient
import com.botem.domain.friend.dto.request.KakaoFriendSyncRequest
import com.botem.domain.friend.dto.response.KakaoFriendConnectionResult
import com.botem.domain.friend.exception.FriendErrorCode
import com.botem.domain.user.repository.UserRepository
import com.botem.global.exception.BusinessException
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class KakaoFriendSyncServiceTest {

    private val kakaoOAuthClient = mock(KakaoOAuthClient::class.java)
    private val friendService = mock(FriendService::class.java)
    private val meterRegistry = SimpleMeterRegistry()
    private val userRepository = mock(UserRepository::class.java)
    private val service = KakaoFriendSyncService(kakaoOAuthClient, friendService, meterRegistry, userRepository)

    @Test
    fun `카카오 계정이 일치하면 연결 집계와 동기화 시각을 반환한다`() {
        given(userRepository.findKakaoIdById(USER_ID)).willReturn(KAKAO_ID)
        given(kakaoOAuthClient.getFriendSyncProfile("code", null, KAKAO_ID))
            .willReturn(KakaoFriendSyncProfile(kakaoId = KAKAO_ID, friendKakaoIds = listOf(2L, 3L)))
        given(friendService.syncKakaoFriends(USER_ID, KAKAO_ID, listOf(2L, 3L)))
            .willReturn(
                KakaoFriendConnectionResult(
                    syncedAt = SYNCED_AT,
                    kakaoFriendCount = 2,
                    activeBotemMemberCount = 2,
                    alreadyConnectedCount = 1,
                    excludedByRemovalCount = 0,
                    newlyConnectedCount = 1,
                ),
            )

        val response = service.sync(USER_ID, KakaoFriendSyncRequest(code = "code"))

        assertEquals(SYNCED_AT, response.syncedAt)
        assertEquals(1, response.newlyConnectedCount)
        assertEquals(1.0, meterRegistry.counter("kakao.friend.sync", "result", "success").count())
        verify(friendService).syncKakaoFriends(USER_ID, KAKAO_ID, listOf(2L, 3L))
    }

    @Test
    fun `카카오 계정 불일치가 발생하면 실패 지표를 남기고 예외를 전달한다`() {
        given(userRepository.findKakaoIdById(USER_ID)).willReturn(KAKAO_ID)
        given(kakaoOAuthClient.getFriendSyncProfile("other-account-code", null, KAKAO_ID))
            .willThrow(BusinessException(FriendErrorCode.KAKAO_ACCOUNT_MISMATCH))

        val exception = assertFailsWith<BusinessException> {
            service.sync(USER_ID, KakaoFriendSyncRequest(code = "other-account-code"))
        }

        assertEquals(FriendErrorCode.KAKAO_ACCOUNT_MISMATCH, exception.errorCode)
        assertEquals(1.0, meterRegistry.counter("kakao.friend.sync", "result", "failure").count())
    }

    @Test
    fun `예상하지 못한 동기화 오류도 실패 지표를 남기고 전달한다`() {
        given(userRepository.findKakaoIdById(USER_ID)).willReturn(KAKAO_ID)
        given(kakaoOAuthClient.getFriendSyncProfile("failed-code", null, KAKAO_ID))
            .willThrow(IllegalStateException("kakao response parsing failed"))

        assertFailsWith<IllegalStateException> {
            service.sync(USER_ID, KakaoFriendSyncRequest(code = "failed-code"))
        }

        assertEquals(1.0, meterRegistry.counter("kakao.friend.sync", "result", "failure").count())
    }

    companion object {
        private const val USER_ID = 1L
        private const val KAKAO_ID = 100L
        private const val OTHER_KAKAO_ID = 200L
        private val SYNCED_AT = LocalDateTime.of(2026, 12, 17, 5, 0)
    }
}

package com.botem.domain.friend.service

import com.botem.domain.friend.repository.FriendRemovalRepository
import com.botem.domain.friend.repository.FriendshipRepository
import com.botem.domain.friend.exception.FriendErrorCode
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.user.entity.User
import com.botem.domain.user.entity.UserStatus
import com.botem.domain.user.repository.UserRepository
import com.botem.domain.user.service.UserService
import java.time.Clock
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions

class FriendServiceLoginSyncTest {

    private val friendshipRepository = mock(FriendshipRepository::class.java)
    private val friendRemovalRepository = mock(FriendRemovalRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val userService = mock(UserService::class.java)
    private val fundingRepository = mock(FundingRepository::class.java)
    private val friendService = FriendService(
        friendshipRepository,
        friendRemovalRepository,
        userRepository,
        userService,
        fundingRepository,
        Clock.systemUTC(),
    )

    @Test
    fun `로그인 자동 연결은 이미 연결된 친구만 있으면 회원 행을 잠그지 않는다`() {
        val alreadyConnectedFriend = User(kakaoId = FRIEND_KAKAO_ID, nickname = "민지", profileImageUrl = null).withId(FRIEND_ID)
        given(userRepository.findAllByKakaoIdInAndStatus(setOf(FRIEND_KAKAO_ID), UserStatus.ACTIVE))
            .willReturn(listOf(alreadyConnectedFriend))
        given(friendshipRepository.findFriendIds(USER_ID, listOf(FRIEND_ID))).willReturn(listOf(FRIEND_ID))
        given(friendRemovalRepository.findRemovedCounterpartIds(USER_ID, listOf(FRIEND_ID))).willReturn(emptyList())

        val result = friendService.connectKakaoFriends(USER_ID, listOf(FRIEND_KAKAO_ID))

        assertEquals(1, result.alreadyConnectedCount)
        assertEquals(0, result.newlyConnectedCount)
        verifyNoInteractions(userService)
    }

    @Test
    fun `수동 동기화는 잠그지 않은 기존 친구가 재조회에서 사라져도 관계를 다시 저장하지 않는다`() {
        val me = User(kakaoId = USER_KAKAO_ID, nickname = "지유", profileImageUrl = null).withId(USER_ID)
        val alreadyConnectedFriend = User(kakaoId = FRIEND_KAKAO_ID, nickname = "민지", profileImageUrl = null).withId(FRIEND_ID)
        given(userRepository.findKakaoIdById(USER_ID)).willReturn(USER_KAKAO_ID)
        given(userRepository.findAllByKakaoIdInAndStatus(setOf(FRIEND_KAKAO_ID), UserStatus.ACTIVE))
            .willReturn(listOf(alreadyConnectedFriend))
        given(friendshipRepository.findFriendIds(USER_ID, listOf(FRIEND_ID)))
            .willReturn(listOf(FRIEND_ID), emptyList())
        given(friendRemovalRepository.findRemovedCounterpartIds(USER_ID, listOf(FRIEND_ID)))
            .willReturn(emptyList(), emptyList())
        given(userService.lockActiveUser(USER_ID)).willReturn(me)
        given(userRepository.findAllByIdInAndStatus(listOf(FRIEND_ID), UserStatus.ACTIVE))
            .willReturn(listOf(alreadyConnectedFriend))

        val result = friendService.syncKakaoFriends(USER_ID, USER_KAKAO_ID, listOf(FRIEND_KAKAO_ID))

        assertEquals(0, result.newlyConnectedCount)
        assertEquals(0, result.activeBotemMemberCount)
        verify(friendshipRepository).saveAll(emptyList())
    }

    @Test
    fun `친구 관계가 없는 회원 삭제 요청은 대상 회원 행을 잠그지 않는다`() {
        given(friendshipRepository.existsByUserIdAndFriendId(USER_ID, FRIEND_ID)).willReturn(false)

        val exception = assertFailsWith<com.botem.global.exception.BusinessException> {
            friendService.deleteFriend(USER_ID, FRIEND_ID)
        }

        assertEquals(FriendErrorCode.FRIEND_NOT_FOUND, exception.errorCode)
        verifyNoInteractions(userService)
    }

    @Test
    fun `카카오 계정이 일치하지 않으면 친구 후보 조회와 회원 잠금 전에 거절한다`() {
        given(userRepository.findKakaoIdById(USER_ID)).willReturn(USER_KAKAO_ID)

        val exception = assertFailsWith<com.botem.global.exception.BusinessException> {
            friendService.syncKakaoFriends(USER_ID, 999L, listOf(FRIEND_KAKAO_ID))
        }

        assertEquals(FriendErrorCode.KAKAO_ACCOUNT_MISMATCH, exception.errorCode)
        verifyNoInteractions(userService, friendshipRepository, friendRemovalRepository)
        org.mockito.Mockito.verify(userRepository, org.mockito.Mockito.never())
            .findAllByKakaoIdInAndStatus(setOf(FRIEND_KAKAO_ID), UserStatus.ACTIVE)
    }

    private fun User.withId(id: Long): User =
        apply {
            User::class.java.getDeclaredField("id").apply { isAccessible = true }.set(this, id)
        }

    companion object {
        private const val USER_ID = 1L
        private const val USER_KAKAO_ID = 1L
        private const val FRIEND_ID = 2L
        private const val FRIEND_KAKAO_ID = 2L
    }
}

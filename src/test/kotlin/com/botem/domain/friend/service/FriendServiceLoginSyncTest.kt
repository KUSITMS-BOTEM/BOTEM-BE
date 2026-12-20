package com.botem.domain.friend.service

import com.botem.domain.friend.repository.FriendRemovalRepository
import com.botem.domain.friend.repository.FriendshipRepository
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.user.entity.User
import com.botem.domain.user.entity.UserStatus
import com.botem.domain.user.repository.UserRepository
import com.botem.domain.user.service.UserService
import java.time.Clock
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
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

    private fun User.withId(id: Long): User =
        apply {
            User::class.java.getDeclaredField("id").apply { isAccessible = true }.set(this, id)
        }

    companion object {
        private const val USER_ID = 1L
        private const val FRIEND_ID = 2L
        private const val FRIEND_KAKAO_ID = 2L
    }
}

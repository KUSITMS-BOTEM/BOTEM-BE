package com.botem.domain.friend.controller

import com.botem.domain.friend.dto.response.FriendListResponse
import com.botem.domain.friend.dto.response.FriendResponse
import com.botem.domain.friend.exception.FriendErrorCode
import com.botem.domain.friend.dto.response.FriendProfileResponse
import com.botem.domain.friend.dto.response.FriendProfileWishResponse
import com.botem.domain.friend.dto.response.FriendWishResponse
import com.botem.domain.friend.dto.response.KakaoFriendSyncResponse
import com.botem.domain.friend.service.FriendProfileService
import com.botem.domain.friend.service.FriendService
import com.botem.domain.friend.service.KakaoFriendSyncService
import com.botem.global.exception.AuthErrorCode
import com.botem.global.exception.BusinessException
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.http.MediaType
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.LocalDateTime
import java.time.MonthDay

@WebMvcTest(controllers = [FriendController::class])
class FriendControllerTest {

    @Autowired
    private lateinit var mockMvc: MockMvc

    @MockitoBean
    private lateinit var friendService: FriendService

    @MockitoBean
    private lateinit var friendProfileService: FriendProfileService

    @MockitoBean
    private lateinit var kakaoFriendSyncService: KakaoFriendSyncService

    @Test
    fun `위시 프로필 키로 친구를 맺는다`() {
        mockMvc.perform(
            post("/api/friends")
                .with(loggedIn())
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{ "wishProfileKey": "$WISH_PROFILE_KEY" }"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))

        verify(friendService).addFriend(USER_ID, WISH_PROFILE_KEY)
    }

    @Test
    fun `위시 프로필 키가 비어 있으면 400을 반환한다`() {
        mockMvc.perform(
            post("/api/friends")
                .with(loggedIn())
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{ "wishProfileKey": " " }"""),
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error.code").value("COMMON_001"))

        verifyNoInteractions(friendService)
    }

    @Test
    fun `친구 목록을 생일 MM-dd 형식으로 조회한다`() {
        val friend = FriendResponse(
            userId = FRIEND_ID,
            name = "민지",
            profileImageUrl = null,
            birthday = MonthDay.of(10, 24),
            birthdayDday = 3,
            wishCount = 2,
            fundingInProgress = true,
            surpriseFundingInProgress = false,
            fundingDeadline = LocalDateTime.of(2026, 10, 30, 23, 59, 59),
        )
        given(friendService.getFriends(USER_ID)).willReturn(
            FriendListResponse(totalCount = 1, upcomingBirthdayFriends = listOf(friend), friends = listOf(friend)),
        )

        mockMvc.perform(get("/api/friends").with(loggedIn()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.totalCount").value(1))
            .andExpect(jsonPath("$.data.upcomingBirthdayFriends[0].birthdayDday").value(3))
            .andExpect(jsonPath("$.data.friends[0].name").value("민지"))
            .andExpect(jsonPath("$.data.friends[0].birthday").value("10-24"))
            .andExpect(jsonPath("$.data.friends[0].wishCount").value(2))
            .andExpect(jsonPath("$.data.friends[0].fundingInProgress").value(true))
            .andExpect(jsonPath("$.data.friends[0].surpriseFundingInProgress").value(false))
            .andExpect(jsonPath("$.data.friends[0].fundingDeadline").value("2026-10-30T23:59:59"))
    }

    @Test
    fun `카카오 친구를 동기화하고 집계 결과를 반환한다`() {
        given(kakaoFriendSyncService.sync(USER_ID, com.botem.domain.friend.dto.request.KakaoFriendSyncRequest("code", null)))
            .willReturn(
                KakaoFriendSyncResponse(
                    syncedAt = LocalDateTime.of(2026, 12, 17, 14, 0),
                    kakaoFriendCount = 5,
                    activeBotemMemberCount = 3,
                    alreadyConnectedCount = 1,
                    excludedByRemovalCount = 1,
                    newlyConnectedCount = 1,
                ),
            )

        mockMvc.perform(
            post("/api/friends/kakao-sync")
                .with(loggedIn())
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{ "code": "code" }"""),
        )
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.kakaoFriendCount").value(5))
            .andExpect(jsonPath("$.data.newlyConnectedCount").value(1))
            .andExpect(jsonPath("$.data.syncedAt").value("2026-12-17T14:00:00"))
    }

    @Test
    fun `카카오 친구 동기화의 인가 코드가 비어 있으면 400을 반환한다`() {
        mockMvc.perform(
            post("/api/friends/kakao-sync")
                .with(loggedIn())
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{ "code": " " }"""),
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error.code").value("COMMON_001"))

        verifyNoInteractions(kakaoFriendSyncService)
    }

    @Test
    fun `다른 카카오 계정으로 동기화하면 403을 반환한다`() {
        willThrow(BusinessException(FriendErrorCode.KAKAO_ACCOUNT_MISMATCH))
            .given(kakaoFriendSyncService)
            .sync(USER_ID, com.botem.domain.friend.dto.request.KakaoFriendSyncRequest("other-code", null))

        mockMvc.perform(
            post("/api/friends/kakao-sync")
                .with(loggedIn())
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{ "code": "other-code" }"""),
        )
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.error.code").value("FRIEND_004"))
    }

    @Test
    fun `카카오 친구 제공 동의가 없으면 400을 반환한다`() {
        willThrow(BusinessException(AuthErrorCode.KAKAO_FRIENDS_CONSENT_REQUIRED))
            .given(kakaoFriendSyncService)
            .sync(USER_ID, com.botem.domain.friend.dto.request.KakaoFriendSyncRequest("code-without-friends-consent", null))

        mockMvc.perform(
            post("/api/friends/kakao-sync")
                .with(loggedIn())
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{ "code": "code-without-friends-consent" }"""),
        )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error.code").value("AUTH_008"))
    }

    @Test
    fun `친구를 끊고 친구가 아니면 404를 반환한다`() {
        mockMvc.perform(delete("/api/friends/$FRIEND_ID").with(loggedIn()).with(csrf()))
            .andExpect(status().isOk)

        verify(friendService).deleteFriend(USER_ID, FRIEND_ID)

        willThrow(BusinessException(FriendErrorCode.FRIEND_NOT_FOUND)).given(friendService).deleteFriend(USER_ID, FRIEND_ID)

        mockMvc.perform(delete("/api/friends/$FRIEND_ID").with(loggedIn()).with(csrf()))
            .andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error.code").value("FRIEND_002"))
    }

    @Test
    fun `친구 프로필과 친구 위시 상세를 조회한다`() {
        given(friendProfileService.getFriendProfile(USER_ID, FRIEND_ID)).willReturn(
            FriendProfileResponse(
                userId = FRIEND_ID,
                name = "지유",
                profileImageUrl = null,
                birthday = MonthDay.of(10, 24),
                birthdayDday = 3L,
                fundings = emptyList(),
                wishesVisible = true,
                wishCount = 1,
                wishes = listOf(FriendProfileWishResponse(11L, "모자", "https://image.example.com/cap.jpg", 429_000L)),
            ),
        )
        given(friendProfileService.getFriendWish(USER_ID, FRIEND_ID, 11L)).willReturn(
            FriendWishResponse(
                11L,
                "모자",
                "https://image.example.com/cap.jpg",
                429_000L,
                "https://shop.example.com",
                null,
                31L,
                "abcdef0123456789abcdef0123456789",
            ),
        )

        mockMvc.perform(get("/api/friends/$FRIEND_ID/profile").with(loggedIn()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.birthday").value("10-24"))
            .andExpect(jsonPath("$.data.wishes[0].wishId").value(11))
        mockMvc.perform(get("/api/friends/$FRIEND_ID/wishes/11").with(loggedIn()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.activeSurpriseFundingId").value(31))
            .andExpect(jsonPath("$.data.activeSurpriseShareKey").value("abcdef0123456789abcdef0123456789"))
    }

    @Test
    fun `진행 중인 서프라이즈가 없으면 친구 위시 상세의 서프라이즈 정보는 null이다`() {
        given(friendProfileService.getFriendWish(USER_ID, FRIEND_ID, 11L)).willReturn(
            FriendWishResponse(
                11L,
                "모자",
                "https://image.example.com/cap.jpg",
                429_000L,
                "https://shop.example.com",
                null,
                null,
                null,
            ),
        )

        mockMvc.perform(get("/api/friends/$FRIEND_ID/wishes/11").with(loggedIn()))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.data.activeSurpriseFundingId").value(nullValue()))
            .andExpect(jsonPath("$.data.activeSurpriseShareKey").value(nullValue()))
    }

    private fun loggedIn() = authentication(UsernamePasswordAuthenticationToken(USER_ID, null, emptyList()))

    companion object {
        private const val USER_ID = 1L
        private const val FRIEND_ID = 2L
        private const val WISH_PROFILE_KEY = "8f0c6d779fae47f3a979302f2782d20f"
    }
}

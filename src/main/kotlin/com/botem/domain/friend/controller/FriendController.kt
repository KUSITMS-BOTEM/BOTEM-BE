package com.botem.domain.friend.controller

import com.botem.domain.friend.controller.docs.FriendControllerDocs
import com.botem.domain.friend.dto.request.AddFriendRequest
import com.botem.domain.friend.dto.request.KakaoFriendSyncRequest
import com.botem.domain.friend.dto.response.FriendListResponse
import com.botem.domain.friend.dto.response.FriendProfileResponse
import com.botem.domain.friend.dto.response.FriendWishResponse
import com.botem.domain.friend.dto.response.KakaoFriendSyncResponse
import com.botem.domain.friend.service.FriendProfileService
import com.botem.domain.friend.service.KakaoFriendSyncService
import com.botem.domain.friend.service.FriendService
import com.botem.global.response.ApiResponse
import jakarta.validation.Valid
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/friends")
class FriendController(
    private val friendService: FriendService,
    private val friendProfileService: FriendProfileService,
    private val kakaoFriendSyncService: KakaoFriendSyncService,
) : FriendControllerDocs {

    @PostMapping
    override fun addFriend(
        @AuthenticationPrincipal userId: Long,
        @Valid @RequestBody request: AddFriendRequest,
    ): ApiResponse<Nothing> {
        friendService.addFriend(userId, request.wishProfileKey)

        return ApiResponse.success()
    }

    @GetMapping
    override fun getFriends(
        @AuthenticationPrincipal userId: Long,
    ): ApiResponse<FriendListResponse> =
        ApiResponse.success(friendService.getFriends(userId))

    @PostMapping("/kakao-sync")
    override fun syncKakaoFriends(
        @AuthenticationPrincipal userId: Long,
        @Valid @RequestBody request: KakaoFriendSyncRequest,
    ): ApiResponse<KakaoFriendSyncResponse> =
        ApiResponse.success(kakaoFriendSyncService.sync(userId, request))

    @GetMapping("/{friendId}/profile")
    override fun getFriendProfile(
        @AuthenticationPrincipal userId: Long,
        @PathVariable friendId: Long,
    ): ApiResponse<FriendProfileResponse> =
        ApiResponse.success(friendProfileService.getFriendProfile(userId, friendId))

    @GetMapping("/{friendId}/wishes/{wishId}")
    override fun getFriendWish(
        @AuthenticationPrincipal userId: Long,
        @PathVariable friendId: Long,
        @PathVariable wishId: Long,
    ): ApiResponse<FriendWishResponse> =
        ApiResponse.success(friendProfileService.getFriendWish(userId, friendId, wishId))

    @DeleteMapping("/{friendId}")
    override fun deleteFriend(
        @AuthenticationPrincipal userId: Long,
        @PathVariable friendId: Long,
    ): ApiResponse<Nothing> {
        friendService.deleteFriend(userId, friendId)

        return ApiResponse.success()
    }
}

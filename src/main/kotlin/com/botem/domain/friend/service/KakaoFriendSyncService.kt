package com.botem.domain.friend.service

import com.botem.domain.auth.client.KakaoOAuthClient
import com.botem.domain.friend.dto.request.KakaoFriendSyncRequest
import com.botem.domain.friend.dto.response.KakaoFriendSyncResponse
import java.time.Clock
import java.time.LocalDateTime
import org.springframework.stereotype.Service

@Service
class KakaoFriendSyncService(
    private val kakaoOAuthClient: KakaoOAuthClient,
    private val friendService: FriendService,
    private val clock: Clock,
) {

    // 카카오 호출은 DB 트랜잭션을 열기 전에 끝내 외부 지연 동안 DB 커넥션을 점유하지 않는다.
    fun sync(userId: Long, request: KakaoFriendSyncRequest): KakaoFriendSyncResponse {
        val kakaoProfile = kakaoOAuthClient.getFriendSyncProfile(request.code, request.redirectUri)
        val syncedAt = LocalDateTime.now(clock)
        val result = friendService.syncKakaoFriends(
            userId = userId,
            expectedKakaoId = kakaoProfile.kakaoId,
            friendKakaoIds = kakaoProfile.friendKakaoIds,
            syncedAt = syncedAt,
        )

        return KakaoFriendSyncResponse.from(result, syncedAt)
    }
}

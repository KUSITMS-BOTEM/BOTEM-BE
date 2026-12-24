package com.botem.domain.friend.dto.response

import java.time.LocalDateTime

data class KakaoFriendSyncResponse(
    val syncedAt: LocalDateTime,
    val kakaoFriendCount: Int,
    val activeBotemMemberCount: Int,
    val alreadyConnectedCount: Int,
    val excludedByRemovalCount: Int,
    val newlyConnectedCount: Int,
) {
    companion object {
        fun from(result: KakaoFriendConnectionResult, syncedAt: LocalDateTime) =
            KakaoFriendSyncResponse(
                syncedAt = syncedAt,
                kakaoFriendCount = result.kakaoFriendCount,
                activeBotemMemberCount = result.activeBotemMemberCount,
                alreadyConnectedCount = result.alreadyConnectedCount,
                excludedByRemovalCount = result.excludedByRemovalCount,
                newlyConnectedCount = result.newlyConnectedCount,
            )
    }
}

package com.botem.domain.friend.dto.response

import java.time.LocalDateTime

// 카카오 응답을 그대로 노출하지 않고, 보탬 친구 연결 정책을 적용한 뒤의 집계만 반환한다.
data class KakaoFriendConnectionResult(
    val syncedAt: LocalDateTime? = null,
    val kakaoFriendCount: Int,
    val activeBotemMemberCount: Int = 0,
    val alreadyConnectedCount: Int = 0,
    val excludedByRemovalCount: Int = 0,
    val newlyConnectedCount: Int = 0,
) {
    companion object {
        fun empty(syncedAt: LocalDateTime? = null) = KakaoFriendConnectionResult(syncedAt = syncedAt, kakaoFriendCount = 0)
    }
}

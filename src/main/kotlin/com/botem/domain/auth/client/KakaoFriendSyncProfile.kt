package com.botem.domain.auth.client

// 수동 동기화 요청 한 번에서만 사용하는 카카오 계정·친구 목록 정보다. Access Token은 이 경계를 넘기지 않는다.
data class KakaoFriendSyncProfile(
    val kakaoId: Long,
    val friendKakaoIds: List<Long>,
)

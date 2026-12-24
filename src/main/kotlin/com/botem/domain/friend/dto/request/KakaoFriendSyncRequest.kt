package com.botem.domain.friend.dto.request

import jakarta.validation.constraints.NotBlank

data class KakaoFriendSyncRequest(
    @field:NotBlank
    val code: String,
    val redirectUri: String? = null,
)

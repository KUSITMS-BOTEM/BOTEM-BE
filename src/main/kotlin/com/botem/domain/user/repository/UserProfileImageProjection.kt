package com.botem.domain.user.repository

interface UserProfileImageProjection {
    val userId: Long
    val profileImageUrl: String?
}

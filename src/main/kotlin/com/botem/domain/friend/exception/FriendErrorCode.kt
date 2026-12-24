package com.botem.domain.friend.exception

import com.botem.global.exception.ErrorCode
import org.springframework.http.HttpStatus

enum class FriendErrorCode(
    override val status: HttpStatus,
    override val code: String,
    override val message: String,
) : ErrorCode {
    FRIEND_TARGET_NOT_FOUND(HttpStatus.NOT_FOUND, "FRIEND_001", "친구를 맺을 회원을 찾을 수 없습니다."),
    FRIEND_NOT_FOUND(HttpStatus.NOT_FOUND, "FRIEND_002", "친구가 아닌 회원입니다."),
    WISH_PROFILE_NOT_FOUND(HttpStatus.NOT_FOUND, "FRIEND_003", "위시 프로필을 찾을 수 없습니다."),
    KAKAO_ACCOUNT_MISMATCH(HttpStatus.FORBIDDEN, "FRIEND_004", "현재 로그인한 카카오 계정과 일치하지 않습니다."),
}

package com.botem.global.exception

import org.springframework.http.HttpStatus

enum class AuthErrorCode(
    override val status: HttpStatus,
    override val code: String,
    override val message: String,
) : ErrorCode {
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "AUTH_001", "인증이 필요합니다."),
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED, "AUTH_002", "유효하지 않은 토큰입니다."),
    EXPIRED_TOKEN(HttpStatus.UNAUTHORIZED, "AUTH_003", "만료된 토큰입니다."),
    KAKAO_LOGIN_FAILED(HttpStatus.BAD_REQUEST, "AUTH_004", "카카오 로그인에 실패했습니다."),
    INVALID_REDIRECT_URI(HttpStatus.BAD_REQUEST, "AUTH_005", "허용되지 않은 redirect URI입니다."),
    WITHDRAWN_USER(HttpStatus.UNAUTHORIZED, "AUTH_006", "탈퇴한 사용자입니다."),
    KAKAO_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AUTH_007", "카카오 로그인 서비스를 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요."),
    KAKAO_FRIENDS_CONSENT_REQUIRED(HttpStatus.BAD_REQUEST, "AUTH_008", "카카오 친구 목록 제공 동의가 필요합니다."),
    KAKAO_FRIENDS_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AUTH_009", "카카오 친구 목록을 일시적으로 조회할 수 없습니다. 잠시 후 다시 시도해 주세요."),
}

package com.botem.domain.auth.client

// 카카오 친구 API가 응답 본문을 반환하지 않은 경우 회로 실패로 집계한다.
class KakaoFriendsEmptyBodyException : RuntimeException()

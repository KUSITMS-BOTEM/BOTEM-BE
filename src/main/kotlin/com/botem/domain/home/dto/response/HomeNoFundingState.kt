package com.botem.domain.home.dto.response

enum class HomeNoFundingState {
    WISH_RECOMMENDATION,
    EMPTY,

    // 홈에 표시할 펀딩이 있어 펀딩 목록(/api/home/fundings)을 보여줘야 하는 상태
    HAS_FUNDING,
}

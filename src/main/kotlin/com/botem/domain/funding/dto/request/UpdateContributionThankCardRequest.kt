package com.botem.domain.funding.dto.request

import com.botem.domain.funding.entity.ThankCardColor

// 수정은 화면의 현재 값을 통째로 받는다. 색상을 생략했을 때 LIME으로 덮어쓰지 않도록 필수다
data class UpdateContributionThankCardRequest(
    val message: String,
    val paperColor: ThankCardColor,
)

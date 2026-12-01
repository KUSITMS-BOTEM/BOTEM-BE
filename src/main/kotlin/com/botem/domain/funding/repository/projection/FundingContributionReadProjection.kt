package com.botem.domain.funding.repository.projection

import java.time.LocalDateTime

// 펀딩 참여 정보 Read Model에 필요한 컬럼만 담는 조회 전용 Projection이다.
// status는 native query의 enum 변환에 의존하지 않도록 DB 문자열 그대로 받고 서비스에서 enum으로 변환한다.
interface FundingContributionReadProjection {
    val contributionId: Long
    val participantUserId: Long?
    val participantName: String
    val amount: Long
    val status: String
    val createdAt: LocalDateTime
    val profileImageUrl: String?
}

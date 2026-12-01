package com.botem.domain.funding.dto.response

import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.entity.FundingType
import com.botem.global.file.FileUrl
import java.time.LocalDateTime

// 개설자 전용 펀딩 관리 화면. 개설자에게도 참여자별 금액은 반환하지 않는다
data class OwnerFundingDetailResponse(
    val fundingId: Long,
    val shareKey: String,
    val type: FundingType,
    val title: String?,
    // 화면 제목('{이름}의 펀딩', '{이름}의 서프라이즈')에 쓰는 주인공 이름. 실명이 없으면 닉네임
    val celebrantName: String,
    val story: String?,
    val promise: String?,
    val product: FundingDetailProductResponse,
    val productChanged: Boolean,
    val productChangedAt: LocalDateTime?,
    val targetAmount: Long,
    // '한 명당 ○원씩 추천 중' 표시용. 없으면 null
    val recommendedAmount: Long?,
    val deadline: LocalDateTime,
    val revealAt: LocalDateTime?,
    // 서프라이즈 받는 사람이 탈퇴했으면 true ('받는 사람이 보탬을 떠났어요'). 생일 펀딩은 false
    val recipientWithdrawn: Boolean,
    val remainingDays: Long?,
    // 현재 모인 금액(입금 확인 완료 합계). 개설자에게만 보여준다
    val confirmedAmount: Long,
    val confirmedPercentage: Int,
    val pendingPercentage: Int,
    val pendingContributionCount: Int,
    val targetReached: Boolean,
    val extended: Boolean,
    val earlyClosedAt: LocalDateTime?,
    // 서프라이즈 주최자가 선물 준비를 완료한 시각. 마감 · 선물 준비와 준비 완료 · 공유 화면 분기에 쓴다
    val giftPreparedAt: LocalDateTime?,
    val participantCount: Int,
    val participants: List<OwnerFundingParticipantResponse>,
    val messageCount: Long,
    val managementState: FundingManagementState,
    val actions: FundingManagementActionsResponse,
)

// 입금 대조를 위해 참여 기록마다 한 줄. order는 사람 기준 첫 참여 순서로 역할 배지에 쓴다
data class OwnerFundingParticipantResponse(
    val contributionId: Long,
    val order: Int,
    val name: String,
    @FileUrl val profileImageUrl: String?,
    val status: ContributionStatus,
    val participatedAt: LocalDateTime,
    val thankCardSent: Boolean,
    val thankCardSentAt: LocalDateTime?,
)

data class FundingManagementActionsResponse(
    val canCloseEarly: Boolean,
    val canExtend: Boolean,
    val canChangeProduct: Boolean,
    val canReissueShareCard: Boolean,
)

enum class FundingManagementState {
    NO_PARTICIPANTS,
    IN_PROGRESS,
    TARGET_REACHED,
    CLOSED,
}

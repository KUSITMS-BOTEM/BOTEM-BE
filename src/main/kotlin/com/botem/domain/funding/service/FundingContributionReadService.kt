package com.botem.domain.funding.service

import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.repository.ContributionRepository
import com.botem.domain.funding.repository.projection.FundingContributionReadProjection
import com.botem.domain.user.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

// 여러 화면이 공유하는 보탬 조회 규칙을 한곳에 둔다.
// 화면별 권한·상태 판단과 응답 DTO 조립은 각 서비스의 책임으로 남긴다.
@Service
class FundingContributionReadService(
    private val contributionRepository: ContributionRepository,
    private val userRepository: UserRepository,
) {

    @Transactional(readOnly = true)
    fun readActiveContributions(fundingId: Long): FundingContributionReadModel {
        val projections = contributionRepository.findActiveReadProjectionsByFundingId(fundingId)
        if (projections.isEmpty()) {
            return FundingContributionReadModel(emptyList())
        }
        val profileImageUrlsByUserId = userRepository.findProfileImageProjectionsByIdIn(
            projections.mapNotNull(FundingContributionReadProjection::participantUserId).toSet(),
        ).associate { it.userId to it.profileImageUrl }
        val contributions = projections.map { projection ->
            FundingContributionReadRow.from(
                projection,
                projection.participantUserId?.let(profileImageUrlsByUserId::get),
            )
        }
        return FundingContributionReadModel(contributions)
    }
}

data class FundingContributionReadModel(
    val contributions: List<FundingContributionReadRow>,
) {

    fun amountOf(status: ContributionStatus): Long =
        contributions.asSequence()
            .filter { it.status == status }
            .sumOf(FundingContributionReadRow::amount)

    fun countOf(status: ContributionStatus): Int = contributions.count { it.status == status }

    // 로그인 참여자는 첫 참여 하나만, 비회원 참여자는 보탬마다 한 명으로 표현한다.
    fun firstContributionsByParticipant(): List<FundingContributionReadRow> {
        val seenUserIds = mutableSetOf<Long>()
        return contributions.filter { contribution ->
            contribution.participantUserId?.let(seenUserIds::add) ?: true
        }
    }

    fun participantCount(): Int = firstContributionsByParticipant().size

    // 관리 화면은 보탬 기록을 모두 노출하므로 같은 회원의 보탬에는 첫 참여 순서를 공유한다.
    fun participantOrderByContributionId(): Map<Long, Int> {
        val orderByUserId = mutableMapOf<Long, Int>()
        var nextOrder = 1

        return contributions.associate { contribution ->
            val userId = contribution.participantUserId
            val order = if (userId == null) nextOrder++ else orderByUserId.getOrPut(userId) { nextOrder++ }
            contribution.contributionId to order
        }
    }

    fun profileImageUrlOf(contribution: FundingContributionReadRow): String? = contribution.profileImageUrl
}

data class FundingContributionReadRow(
    val contributionId: Long,
    val participantUserId: Long?,
    val participantName: String,
    val amount: Long,
    val status: ContributionStatus,
    val createdAt: java.time.LocalDateTime,
    val profileImageUrl: String?,
) {
    companion object {
        fun from(
            projection: FundingContributionReadProjection,
            profileImageUrl: String?,
        ): FundingContributionReadRow =
            FundingContributionReadRow(
                contributionId = projection.contributionId,
                participantUserId = projection.participantUserId,
                participantName = projection.participantName,
                amount = projection.amount,
                status = ContributionStatus.valueOf(projection.status),
                createdAt = projection.createdAt,
                profileImageUrl = profileImageUrl,
            )
    }
}

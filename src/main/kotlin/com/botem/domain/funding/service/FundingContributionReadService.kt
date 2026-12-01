package com.botem.domain.funding.service

import com.botem.domain.funding.entity.Contribution
import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.repository.ContributionRepository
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
        val contributions = contributionRepository.findAllByFundingIdAndStatusNotOrderByCreatedAtAscIdAsc(
            fundingId,
            ContributionStatus.CANCELLED,
        )
        if (contributions.isEmpty()) {
            return FundingContributionReadModel(emptyList(), emptyMap())
        }

        val profileImageUrlsByUserId = userRepository.findAllById(
            contributions.mapNotNull(Contribution::participantUserId).toSet(),
        ).associate { it.id to it.profileImageUrl }

        return FundingContributionReadModel(contributions, profileImageUrlsByUserId)
    }
}

data class FundingContributionReadModel(
    val contributions: List<Contribution>,
    private val profileImageUrlsByUserId: Map<Long, String?>,
) {

    fun amountOf(status: ContributionStatus): Long =
        contributions.asSequence()
            .filter { it.status == status }
            .sumOf(Contribution::amount)

    fun countOf(status: ContributionStatus): Int = contributions.count { it.status == status }

    // 로그인 참여자는 첫 참여 하나만, 비회원 참여자는 보탬마다 한 명으로 표현한다.
    fun firstContributionsByParticipant(): List<Contribution> {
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
            contribution.id to order
        }
    }

    fun profileImageUrlOf(contribution: Contribution): String? =
        contribution.participantUserId?.let(profileImageUrlsByUserId::get)
}

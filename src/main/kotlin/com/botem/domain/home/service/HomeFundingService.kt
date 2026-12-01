package com.botem.domain.home.service

import com.botem.domain.funding.entity.Funding
import com.botem.domain.funding.entity.FundingStatus
import com.botem.domain.funding.entity.FundingType
import com.botem.domain.funding.repository.ContributionRepository
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.funding.repository.projection.FundingContributionSummary
import com.botem.domain.funding.service.progressPercentage
import com.botem.domain.home.dto.response.HomeFundingCardResponse
import com.botem.domain.home.dto.response.HomeFundingCardType
import com.botem.domain.home.dto.response.HomeFundingListResponse
import com.botem.domain.home.dto.response.HomeFundingParticipantPreviewResponse
import com.botem.domain.home.dto.response.SurpriseStage
import com.botem.domain.user.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

@Service
class HomeFundingService(
    private val fundingRepository: FundingRepository,
    private val contributionRepository: ContributionRepository,
    private val userRepository: UserRepository,
    private val clock: Clock,
) {

    @Transactional(readOnly = true)
    fun getHomeFundings(userId: Long): HomeFundingListResponse {
        val now = LocalDateTime.now(clock)
        // 받는 사람으로서 선물 인증이 남은 서프라이즈도 내가 할 일이라 함께 보여준다
        val fundings = fundingRepository.findAllByOwnerIdAndStatusIn(userId, HOME_CANDIDATE_STATUSES) +
            fundingRepository.findAllByRecipientIdAndTypeAndStatus(
                recipientId = userId,
                type = FundingType.SURPRISE,
                status = FundingStatus.WAITING_GIFT_VERIFICATION,
            )
        val summaries = getContributionSummaries(fundings)
        val participantPreviews = getParticipantPreviews(fundings)
        val recipientNames = getRecipientNames(fundings)
        val cards = fundings.mapNotNull { funding ->
            toCard(
                userId = userId,
                funding = funding,
                summary = summaries[funding.id] ?: FundingContributionSummary.empty(funding.id),
                participantPreviews = participantPreviews[funding.id].orEmpty(),
                recipientName = funding.recipientId?.let(recipientNames::get),
                now = now,
            )
        }
        val activeFundingCount = cards.count { it.cardType == HomeFundingCardType.IN_PROGRESS }

        return HomeFundingListResponse(
            fundingCards = sortCards(cards, fundings),
            activeFundingCount = activeFundingCount,
            canOpenFunding = activeFundingCount < MAX_ACTIVE_FUNDING_COUNT,
        )
    }

    private fun getContributionSummaries(fundings: List<Funding>): Map<Long, FundingContributionSummary> {
        if (fundings.isEmpty()) {
            return emptyMap()
        }

        return contributionRepository.summarizeByFundingIds(fundings.map(Funding::id))
            .associateBy(FundingContributionSummary::fundingId)
    }

    private fun getParticipantPreviews(
        fundings: List<Funding>,
    ): Map<Long, List<HomeFundingParticipantPreviewResponse>> {
        if (fundings.isEmpty()) {
            return emptyMap()
        }

        return contributionRepository.findParticipantPreviewsByFundingIds(fundings.map(Funding::id))
            .groupBy(
                keySelector = { it.fundingId },
                valueTransform = HomeFundingParticipantPreviewResponse::from,
            )
    }

    // 서프라이즈 카드는 주최자와 공개 후 인증 대기인 받는 사람에게만 보이므로 받는 사람 이름을 알려도 비밀이 새지 않는다
    private fun getRecipientNames(fundings: List<Funding>): Map<Long, String> {
        val recipientIds = fundings.mapNotNull(Funding::recipientId).toSet()
        if (recipientIds.isEmpty()) {
            return emptyMap()
        }

        return userRepository.findAllById(recipientIds).associate { it.id to (it.name ?: it.nickname) }
    }

    private fun toCard(
        userId: Long,
        funding: Funding,
        summary: FundingContributionSummary,
        participantPreviews: List<HomeFundingParticipantPreviewResponse>,
        recipientName: String?,
        now: LocalDateTime,
    ): HomeFundingCardResponse? {
        val cardType = when {
            isClosedUnopened(funding, now) -> HomeFundingCardType.CLOSED_UNOPENED
            isOpenedUnverified(funding, userId) -> HomeFundingCardType.OPENED_UNVERIFIED
            isInProgress(funding, summary, now) -> HomeFundingCardType.IN_PROGRESS
            else -> return null
        }
        val remainingDays = if (cardType == HomeFundingCardType.IN_PROGRESS) {
            ChronoUnit.DAYS.between(now.toLocalDate(), cardTargetAt(funding).toLocalDate())
        } else {
            null
        }

        return HomeFundingCardResponse(
            fundingId = funding.id,
            shareKey = funding.shareKey,
            cardType = cardType,
            fundingType = funding.type,
            productName = funding.product.name,
            productImageUrl = funding.product.imageUrl,
            targetAmount = funding.targetAmount,
            participantCount = summary.participantCount,
            participantPreviews = participantPreviews,
            remainingDays = remainingDays,
            confirmedPercentage = progressPercentage(summary.confirmedAmount, funding.targetAmount),
            pendingPercentage = progressPercentage(summary.pendingAmount, funding.targetAmount),
            pendingContributionCount = summary.pendingCount,
            recipientName = recipientName,
            // 결과 조회·열기 API의 마감 전 열기 조건과 같아야 한다
            earlyOpenable = cardType == HomeFundingCardType.IN_PROGRESS &&
                funding.type == FundingType.BIRTHDAY &&
                summary.confirmedAmount >= funding.targetAmount &&
                summary.pendingCount == 0L,
            surpriseStage = if (funding.type == FundingType.SURPRISE) surpriseStageOf(funding, now) else null,
            deadline = funding.deadline,
        )
    }

    private fun surpriseStageOf(funding: Funding, now: LocalDateTime): SurpriseStage =
        when {
            funding.isSurpriseGiftPrepared() -> SurpriseStage.GIFT_PREPARED
            funding.earlyClosedAt != null || !funding.deadline.isAfter(now) -> SurpriseStage.GIFT_PREPARING
            else -> SurpriseStage.IN_PROGRESS
        }

    private fun isClosedUnopened(
        funding: Funding,
        now: LocalDateTime,
    ): Boolean =
        funding.type == FundingType.BIRTHDAY &&
            funding.status in BIRTHDAY_CLOSED_CANDIDATE_STATUSES &&
            funding.isContributionClosed(now) &&
            funding.resultOpenedAt == null

    // 선물 구매 선택 전에도 결과 공개 직후부터 홈에서 인증 흐름으로 진입할 수 있어야 한다.
    // 인증 완료 시 Funding.completedAt이 기록되므로 별도 GiftVerification 조회 없이 N+1을 피한다.
    // 서프라이즈는 받는 사람이 선물을 고른 뒤부터 인증 카드가 되고, 주최자 카드는 공개 시각에 사라진다
    private fun isOpenedUnverified(funding: Funding, userId: Long): Boolean =
        when (funding.type) {
            FundingType.BIRTHDAY -> funding.resultOpenedAt != null && funding.completedAt == null
            FundingType.SURPRISE ->
                funding.recipientId == userId && funding.status == FundingStatus.WAITING_GIFT_VERIFICATION
        }

    private fun isInProgress(
        funding: Funding,
        summary: FundingContributionSummary,
        now: LocalDateTime,
    ): Boolean =
        when (funding.type) {
            FundingType.BIRTHDAY ->
                funding.deadline.isAfter(now) &&
                    (
                        funding.status == FundingStatus.FUNDING ||
                            funding.status == FundingStatus.CLOSED &&
                            summary.confirmedAmount >= funding.targetAmount
                    )

            FundingType.SURPRISE ->
                funding.revealAt?.isAfter(now) == true &&
                    funding.status in SURPRISE_ACTIVE_STATUSES
        }

    private fun sortCards(
        cards: List<HomeFundingCardResponse>,
        fundings: List<Funding>,
    ): List<HomeFundingCardResponse> {
        val fundingById = fundings.associateBy(Funding::id)

        // 진행 중 카드는 등록순이라 마감일을 비교하지 않는다
        return cards.sortedWith(
            compareBy<HomeFundingCardResponse> { sortGroupOf(it) }
                .thenBy { card ->
                    if (sortGroupOf(card) == IN_PROGRESS_GROUP) {
                        null
                    } else {
                        cardTargetAt(fundingById.getValue(card.fundingId))
                    }
                }
                .thenBy(HomeFundingCardResponse::fundingId),
        )
    }

    // 할 일이 남은 카드가 먼저 보이도록 묶는다. 서프라이즈는 공개 전까지 IN_PROGRESS라 단계로 구분한다
    private fun sortGroupOf(card: HomeFundingCardResponse): Int =
        when {
            card.cardType == HomeFundingCardType.CLOSED_UNOPENED &&
                (card.participantCount > 0L || card.pendingContributionCount > 0L) -> 0
            card.surpriseStage == SurpriseStage.GIFT_PREPARING -> 0
            card.cardType == HomeFundingCardType.OPENED_UNVERIFIED -> 1
            card.cardType == HomeFundingCardType.CLOSED_UNOPENED -> 2
            else -> IN_PROGRESS_GROUP
        }

    private fun cardTargetAt(funding: Funding): LocalDateTime =
        when (funding.type) {
            FundingType.BIRTHDAY -> funding.deadline
            FundingType.SURPRISE -> requireNotNull(funding.revealAt)
        }

    companion object {
        private const val MAX_ACTIVE_FUNDING_COUNT = 5
        private const val IN_PROGRESS_GROUP = 3
        private val HOME_CANDIDATE_STATUSES = setOf(
            FundingStatus.FUNDING,
            FundingStatus.CLOSED,
            FundingStatus.GIFT_PREPARING,
            FundingStatus.WAITING_REVEAL,
            FundingStatus.WAITING_GIFT_VERIFICATION,
        )
        private val BIRTHDAY_CLOSED_CANDIDATE_STATUSES = setOf(
            FundingStatus.FUNDING,
            FundingStatus.CLOSED,
        )
        private val SURPRISE_ACTIVE_STATUSES = HOME_CANDIDATE_STATUSES
    }
}

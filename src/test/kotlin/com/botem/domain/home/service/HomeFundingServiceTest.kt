package com.botem.domain.home.service

import com.botem.domain.account.entity.Bank
import com.botem.domain.funding.entity.Funding
import com.botem.domain.funding.entity.FundingPayoutAccountSnapshot
import com.botem.domain.funding.entity.FundingProductSnapshot
import com.botem.domain.funding.entity.FundingStatus
import com.botem.domain.funding.entity.FundingType
import com.botem.domain.funding.repository.ContributionRepository
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.funding.repository.projection.FundingContributionSummary
import com.botem.domain.funding.repository.projection.FundingParticipantPreviewProjection
import com.botem.domain.home.dto.response.HomeFundingCardType
import com.botem.domain.home.dto.response.SurpriseStage
import com.botem.domain.user.entity.User
import com.botem.domain.user.repository.UserRepository
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeFundingServiceTest {

    private val fundingRepository = mock(FundingRepository::class.java)
    private val contributionRepository = mock(ContributionRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val service = HomeFundingService(
        fundingRepository = fundingRepository,
        contributionRepository = contributionRepository,
        userRepository = userRepository,
        clock = Clock.fixed(Instant.parse("2026-11-08T03:00:00Z"), ZoneId.of("Asia/Seoul")),
    )

    @Test
    fun `할 일이 남은 마감 카드, 인증 전, 기간 만료, 진행 중 순서로 정렬한다`() {
        val closedWithParticipant = funding(
            id = 1L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.CLOSED,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
        )
        val surprisePreparing = funding(
            id = 2L,
            type = FundingType.SURPRISE,
            status = FundingStatus.CLOSED,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
            revealAt = LocalDateTime.of(2026, 11, 10, 0, 0),
        )
        val closedWithPendingOnly = funding(
            id = 3L,
            type = FundingType.BIRTHDAY,
            deadline = LocalDateTime.of(2026, 11, 5, 23, 59),
        )
        val openedUnverified = funding(
            id = 4L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.GIFT_PREPARING,
            deadline = LocalDateTime.of(2026, 11, 1, 23, 59),
        ).also { setField(it, "resultOpenedAt", LocalDateTime.of(2026, 11, 2, 9, 0)) }
        val expired = funding(
            id = 5L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.CLOSED,
            deadline = LocalDateTime.of(2026, 10, 30, 23, 59),
        )
        val inProgress = funding(id = 6L, type = FundingType.BIRTHDAY, deadline = LocalDateTime.of(2026, 11, 20, 23, 59))
        val surprisePrepared = funding(
            id = 7L,
            type = FundingType.SURPRISE,
            status = FundingStatus.WAITING_REVEAL,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
            revealAt = LocalDateTime.of(2026, 11, 9, 0, 0),
        )
        // 마감이 더 임박해도 진행 중 카드는 등록순이다
        val inProgressSooner = funding(id = 8L, type = FundingType.BIRTHDAY, deadline = LocalDateTime.of(2026, 11, 9, 23, 59))
        // 마감일이 같으면 fundingId 오름차순이다
        val closedSameDeadline = funding(
            id = 9L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.CLOSED,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
        )
        val fundings = listOf(
            inProgressSooner,
            expired,
            closedSameDeadline,
            surprisePrepared,
            openedUnverified,
            inProgress,
            surprisePreparing,
            closedWithPendingOnly,
            closedWithParticipant,
        )
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES)).willReturn(fundings)
        given(contributionRepository.summarizeByFundingIds(fundings.map(Funding::id))).willReturn(
            listOf(
                summary(fundingId = 1L, confirmedAmount = 30_000L, participantCount = 1L),
                summary(fundingId = 3L, pendingAmount = 10_000L, pendingCount = 1L),
                summary(fundingId = 9L, confirmedAmount = 30_000L, participantCount = 1L),
            ),
        )

        val response = service.getHomeFundings(USER_ID)

        assertEquals(listOf(3L, 1L, 9L, 2L, 4L, 5L, 6L, 7L, 8L), response.fundingCards.map { it.fundingId })
        assertEquals(HomeFundingCardType.CLOSED_UNOPENED, response.fundingCards.single { it.fundingId == 5L }.cardType)
        assertEquals(HomeFundingCardType.OPENED_UNVERIFIED, response.fundingCards.single { it.fundingId == 4L }.cardType)
        assertEquals(1L, response.fundingCards.single { it.fundingId == 8L }.remainingDays)
        assertEquals(4, response.activeFundingCount)
        assertTrue(response.canOpenFunding)
    }

    @Test
    fun `마감 전 목표를 달성하고 확인 대기가 없는 생일 펀딩만 지금 열 수 있다고 표시한다`() {
        val openable = funding(id = 1L, type = FundingType.BIRTHDAY, status = FundingStatus.CLOSED, deadline = LocalDateTime.of(2026, 11, 11, 23, 59))
        val pending = funding(id = 2L, type = FundingType.BIRTHDAY, status = FundingStatus.CLOSED, deadline = LocalDateTime.of(2026, 11, 11, 23, 59))
        val notReached = funding(id = 3L, type = FundingType.BIRTHDAY, deadline = LocalDateTime.of(2026, 11, 11, 23, 59))
        val surprise = funding(
            id = 4L,
            type = FundingType.SURPRISE,
            deadline = LocalDateTime.of(2026, 11, 9, 23, 59),
            revealAt = LocalDateTime.of(2026, 11, 11, 0, 0),
        )
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES))
            .willReturn(listOf(openable, pending, notReached, surprise))
        given(contributionRepository.summarizeByFundingIds(listOf(1L, 2L, 3L, 4L))).willReturn(
            listOf(
                summary(fundingId = 1L, confirmedAmount = 100_000L),
                summary(fundingId = 2L, confirmedAmount = 100_000L, pendingAmount = 10_000L, pendingCount = 1L),
                summary(fundingId = 3L, confirmedAmount = 99_999L),
                summary(fundingId = 4L, confirmedAmount = 100_000L),
            ),
        )

        val earlyOpenable = service.getHomeFundings(USER_ID).fundingCards.associate { it.fundingId to it.earlyOpenable }

        assertEquals(mapOf(1L to true, 2L to false, 3L to false, 4L to false), earlyOpenable)
    }

    @Test
    fun `서프라이즈 카드는 진행 중·선물 준비·준비 완료 단계를 구분하고 생일 카드는 null이다`() {
        val revealAt = LocalDateTime.of(2026, 11, 11, 0, 0)
        val inProgress = funding(id = 1L, type = FundingType.SURPRISE, deadline = LocalDateTime.of(2026, 11, 9, 23, 59), revealAt = revealAt)
        val preparing = funding(
            id = 2L,
            type = FundingType.SURPRISE,
            status = FundingStatus.CLOSED,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
            revealAt = revealAt,
        )
        val prepared = funding(
            id = 3L,
            type = FundingType.SURPRISE,
            status = FundingStatus.WAITING_REVEAL,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
            revealAt = revealAt,
        )
        val birthday = funding(id = 4L, type = FundingType.BIRTHDAY, deadline = LocalDateTime.of(2026, 11, 11, 23, 59))
        // 마감 전이어도 조기 마감했으면 선물 준비 단계다
        val earlyClosed = funding(
            id = 5L,
            type = FundingType.SURPRISE,
            status = FundingStatus.CLOSED,
            deadline = LocalDateTime.of(2026, 11, 9, 23, 59),
            revealAt = revealAt,
        ).also { setField(it, "earlyClosedAt", LocalDateTime.of(2026, 11, 8, 9, 0)) }
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES))
            .willReturn(listOf(inProgress, preparing, prepared, birthday, earlyClosed))

        val stages = service.getHomeFundings(USER_ID).fundingCards.associate { it.fundingId to it.surpriseStage }

        assertEquals(
            mapOf(
                1L to SurpriseStage.IN_PROGRESS,
                2L to SurpriseStage.GIFT_PREPARING,
                3L to SurpriseStage.GIFT_PREPARED,
                4L to null,
                5L to SurpriseStage.GIFT_PREPARING,
            ),
            stages,
        )
    }

    @Test
    fun `서프라이즈 카드에는 받는 사람 이름을, 생일 카드에는 null을 담는다`() {
        val birthday = funding(id = 2L, type = FundingType.BIRTHDAY, deadline = LocalDateTime.of(2026, 11, 11, 23, 59))
        val surprise = funding(
            id = 3L,
            type = FundingType.SURPRISE,
            deadline = LocalDateTime.of(2026, 11, 9, 23, 59),
            revealAt = LocalDateTime.of(2026, 11, 11, 0, 0),
        )
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES))
            .willReturn(listOf(birthday, surprise))
        given(userRepository.findAllById(setOf(2L))).willReturn(
            listOf(User(kakaoId = 2L, nickname = "서준닉", profileImageUrl = null, name = "서준").also { setField(it, "id", 2L) }),
        )

        val names = service.getHomeFundings(USER_ID).fundingCards.associate { it.fundingId to it.recipientName }

        assertEquals(mapOf(2L to null, 3L to "서준"), names)
    }

    @Test
    fun `선물을 고른 서프라이즈는 받는 사람에게 인증 전 카드로, 주최자에게는 공개 후 카드 없이 반환한다`() {
        val giftChosen = funding(
            id = 6L,
            type = FundingType.SURPRISE,
            status = FundingStatus.WAITING_GIFT_VERIFICATION,
            deadline = LocalDateTime.of(2026, 11, 5, 23, 59),
            revealAt = LocalDateTime.of(2026, 11, 7, 0, 0),
        )
        given(
            fundingRepository.findAllByRecipientIdAndTypeAndStatus(
                RECIPIENT_ID,
                FundingType.SURPRISE,
                FundingStatus.WAITING_GIFT_VERIFICATION,
            ),
        ).willReturn(listOf(giftChosen))
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES)).willReturn(listOf(giftChosen))
        given(userRepository.findAllById(setOf(RECIPIENT_ID))).willReturn(
            listOf(User(kakaoId = 2L, nickname = "서준닉", profileImageUrl = null, name = "서준").also { setField(it, "id", RECIPIENT_ID) }),
        )

        val recipientCard = service.getHomeFundings(RECIPIENT_ID).fundingCards.single()
        val ownerCards = service.getHomeFundings(USER_ID).fundingCards

        assertEquals(HomeFundingCardType.OPENED_UNVERIFIED, recipientCard.cardType)
        assertEquals(SurpriseStage.GIFT_PREPARED, recipientCard.surpriseStage)
        assertEquals("서준", recipientCard.recipientName)
        assertTrue(ownerCards.isEmpty())
    }

    @Test
    fun `마감된 생일 펀딩은 상태 전환과 목표 달성 여부에 관계없이 미열람 카드로 반환한다`() {
        val fundingStatusNotChanged = funding(
            id = 1L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.FUNDING,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
        )
        val targetNotReached = funding(
            id = 2L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.CLOSED,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
        )
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES))
            .willReturn(listOf(fundingStatusNotChanged, targetNotReached))
        given(contributionRepository.summarizeByFundingIds(listOf(1L, 2L)))
            .willReturn(
                listOf(
                    summary(fundingId = 1L, confirmedAmount = 100_000L),
                    summary(fundingId = 2L, confirmedAmount = 50_000L),
                ),
            )

        val response = service.getHomeFundings(USER_ID)

        assertEquals(listOf(1L, 2L), response.fundingCards.map { it.fundingId })
        assertTrue(response.fundingCards.all { it.cardType == HomeFundingCardType.CLOSED_UNOPENED })
        assertEquals(50, response.fundingCards[1].confirmedPercentage)
        assertEquals(0, response.activeFundingCount)
    }

    @Test
    fun `조기 마감한 생일 펀딩은 원래 마감일 전이어도 결과를 열기 전까지 미열람 카드로 반환한다`() {
        // 기준 시각 2026-11-08 12:00. 두 펀딩 모두 원래 마감일은 아직 남았다
        val targetNotReached = funding(
            id = 1L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.CLOSED,
            deadline = LocalDateTime.of(2026, 11, 12, 23, 59),
        ).also { setField(it, "earlyClosedAt", LocalDateTime.of(2026, 11, 8, 9, 0)) }
        val targetReached = funding(
            id = 2L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.CLOSED,
            deadline = LocalDateTime.of(2026, 11, 12, 23, 59),
        ).also { setField(it, "earlyClosedAt", LocalDateTime.of(2026, 11, 8, 9, 0)) }
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES))
            .willReturn(listOf(targetNotReached, targetReached))
        given(contributionRepository.summarizeByFundingIds(listOf(1L, 2L)))
            .willReturn(
                listOf(
                    summary(fundingId = 1L, confirmedAmount = 30_000L),
                    summary(fundingId = 2L, confirmedAmount = 100_000L),
                ),
            )

        val response = service.getHomeFundings(USER_ID)

        assertEquals(setOf(1L, 2L), response.fundingCards.map { it.fundingId }.toSet())
        assertTrue(response.fundingCards.all { it.cardType == HomeFundingCardType.CLOSED_UNOPENED })
        assertTrue(response.fundingCards.none { it.earlyOpenable })
        assertEquals(0, response.activeFundingCount)
    }

    @Test
    fun `결과를 연 생일 펀딩은 선물 선택 전후와 조기 공개 여부에 관계없이 인증 완료 전 카드로 반환한다`() {
        val openedBeforeGiftChoice = funding(
            id = 1L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.GIFT_PREPARING,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
        ).also { setField(it, "resultOpenedAt", LocalDateTime.of(2026, 11, 8, 9, 0)) }
        val openedAfterGiftChoice = funding(
            id = 2L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.WAITING_GIFT_VERIFICATION,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
        ).also { setField(it, "resultOpenedAt", LocalDateTime.of(2026, 11, 8, 9, 0)) }
        val earlyOpened = funding(
            id = 3L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.GIFT_PREPARING,
            deadline = LocalDateTime.of(2026, 11, 12, 23, 59),
        ).also {
            setField(it, "earlyClosedAt", LocalDateTime.of(2026, 11, 8, 8, 0))
            setField(it, "resultOpenedAt", LocalDateTime.of(2026, 11, 8, 9, 0))
        }
        val completed = funding(
            id = 4L,
            type = FundingType.BIRTHDAY,
            status = FundingStatus.GIFT_PREPARING,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
        ).also {
            setField(it, "resultOpenedAt", LocalDateTime.of(2026, 11, 8, 9, 0))
            setField(it, "completedAt", LocalDateTime.of(2026, 11, 8, 10, 0))
        }
        val surprise = funding(
            id = 5L,
            type = FundingType.SURPRISE,
            status = FundingStatus.GIFT_PREPARING,
            deadline = LocalDateTime.of(2026, 11, 7, 23, 59),
            revealAt = LocalDateTime.of(2026, 11, 9, 0, 0),
        ).also { setField(it, "resultOpenedAt", LocalDateTime.of(2026, 11, 8, 9, 0)) }
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES))
            .willReturn(listOf(openedBeforeGiftChoice, openedAfterGiftChoice, earlyOpened, completed, surprise))
        given(contributionRepository.summarizeByFundingIds(listOf(1L, 2L, 3L, 4L, 5L)))
            .willReturn(
                listOf(
                    summary(fundingId = 1L, confirmedAmount = 100_000L, participantCount = 3L),
                    summary(fundingId = 2L, confirmedAmount = 100_000L, participantCount = 2L),
                    summary(fundingId = 3L, confirmedAmount = 100_000L, participantCount = 4L),
                ),
            )

        val response = service.getHomeFundings(USER_ID)
        val cards = response.fundingCards.associateBy { it.fundingId }

        assertEquals(setOf(1L, 2L, 3L, 5L), cards.keys)
        assertEquals(HomeFundingCardType.OPENED_UNVERIFIED, cards.getValue(1L).cardType)
        assertEquals(HomeFundingCardType.OPENED_UNVERIFIED, cards.getValue(2L).cardType)
        assertEquals(HomeFundingCardType.OPENED_UNVERIFIED, cards.getValue(3L).cardType)
        assertEquals(100_000L, cards.getValue(1L).targetAmount)
        assertEquals(3L, cards.getValue(1L).participantCount)
        assertEquals(100, cards.getValue(1L).confirmedPercentage)
        assertEquals(HomeFundingCardType.IN_PROGRESS, cards.getValue(5L).cardType)
        assertEquals(1, response.activeFundingCount)
    }

    @Test
    fun `목표 금액과 참여자 집계 및 달성률을 반환하고 진행 중 펀딩이 다섯 개면 개설을 제한한다`() {
        val fundings = (1L..5L).map { id ->
            funding(
                id = id,
                type = FundingType.BIRTHDAY,
                deadline = LocalDateTime.of(2026, 11, 8 + id.toInt(), 23, 59),
            )
        }
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES))
            .willReturn(fundings)
        given(contributionRepository.summarizeByFundingIds(fundings.map(Funding::id)))
            .willReturn(
                listOf(
                    summary(
                        fundingId = 1L,
                        confirmedAmount = 55_000L,
                        pendingAmount = 15_000L,
                        pendingCount = 2L,
                        participantCount = 7L,
                    ),
                ),
            )

        val response = service.getHomeFundings(USER_ID)
        val firstCard = response.fundingCards.first { it.fundingId == 1L }

        assertEquals(100_000L, firstCard.targetAmount)
        assertEquals(7L, firstCard.participantCount)
        assertEquals(55, firstCard.confirmedPercentage)
        assertEquals(15, firstCard.pendingPercentage)
        assertEquals(2L, firstCard.pendingContributionCount)
        assertEquals(5, response.activeFundingCount)
        assertFalse(response.canOpenFunding)
    }

    @Test
    fun `펀딩별 참여자 미리보기를 홈 카드 응답으로 변환한다`() {
        val funding = funding(
            id = 1L,
            type = FundingType.BIRTHDAY,
            deadline = LocalDateTime.of(2026, 11, 15, 23, 59),
        )
        val participantWithImage = participantPreview(
            fundingId = funding.id,
            participantName = "민지",
            profileImageUrl = "https://image.example.com/profile.jpg",
        )
        val guest = participantPreview(
            fundingId = funding.id,
            participantUserId = null,
            participantName = "비회원",
            profileImageUrl = null,
        )
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES))
            .willReturn(listOf(funding))
        given(contributionRepository.summarizeByFundingIds(listOf(funding.id)))
            .willReturn(listOf(summary(fundingId = funding.id, participantCount = 2L)))
        given(contributionRepository.findParticipantPreviewsByFundingIds(listOf(funding.id)))
            .willReturn(listOf(participantWithImage, guest))

        val card = service.getHomeFundings(USER_ID).fundingCards.single()

        assertEquals(2L, card.participantCount)
        assertEquals(listOf("민지", "비회원"), card.participantPreviews.map { it.participantName })
        assertEquals("https://image.example.com/profile.jpg", card.participantPreviews[0].profileImageUrl)
        assertEquals(null, card.participantPreviews[1].profileImageUrl)
    }

    @Test
    fun `조회할 펀딩이 없으면 참여 집계 없이 빈 목록과 개설 가능 상태를 반환한다`() {
        given(fundingRepository.findAllByOwnerIdAndStatusIn(USER_ID, CANDIDATE_STATUSES))
            .willReturn(emptyList())

        val response = service.getHomeFundings(USER_ID)

        assertTrue(response.fundingCards.isEmpty())
        assertEquals(0, response.activeFundingCount)
        assertTrue(response.canOpenFunding)
        verifyNoInteractions(contributionRepository)
    }

    private fun funding(
        id: Long,
        type: FundingType,
        status: FundingStatus = FundingStatus.FUNDING,
        deadline: LocalDateTime,
        revealAt: LocalDateTime? = null,
    ): Funding =
        Funding(
            ownerId = USER_ID,
            recipientId = if (type == FundingType.SURPRISE) 2L else null,
            type = type,
            title = "생일 선물 펀딩",
            targetAmount = 100_000L,
            deadline = deadline,
            revealAt = revealAt,
            story = null,
            promise = null,
            product = FundingProductSnapshot(
                sourceWishId = null,
                name = "무선 헤드폰",
                imageUrl = "https://image.example.com/product.jpg",
                price = 100_000L,
                url = "https://shop.example.com/product",
            ),
            payoutAccount = FundingPayoutAccountSnapshot(
                sourcePayoutAccountId = null,
                bank = Bank.KAKAO_BANK,
                encryptedAccountNumber = "encrypted-account-number",
                accountHolder = "지유",
            ),
        ).also { funding ->
            setField(funding, "id", id)
            setField(funding, "status", status)
        }

    private fun summary(
        fundingId: Long,
        confirmedAmount: Long = 0L,
        pendingAmount: Long = 0L,
        pendingCount: Long = 0L,
        participantCount: Long = 0L,
    ): FundingContributionSummary =
        FundingContributionSummary(
            fundingId = fundingId,
            confirmedAmount = confirmedAmount,
            pendingAmount = pendingAmount,
            pendingCount = pendingCount,
            participantCount = participantCount,
        )

    private fun participantPreview(
        fundingId: Long,
        participantUserId: Long? = 2L,
        participantName: String,
        profileImageUrl: String?,
    ): FundingParticipantPreviewProjection =
        mock(FundingParticipantPreviewProjection::class.java).also { preview ->
            given(preview.fundingId).willReturn(fundingId)
            given(preview.participantUserId).willReturn(participantUserId)
            given(preview.participantName).willReturn(participantName)
            given(preview.profileImageUrl).willReturn(profileImageUrl)
        }

    private fun setField(target: Any, fieldName: String, value: Any) {
        target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(target, value)
        }
    }

    companion object {
        private const val USER_ID = 1L
        private const val RECIPIENT_ID = 2L
        private val CANDIDATE_STATUSES = setOf(
            FundingStatus.FUNDING,
            FundingStatus.CLOSED,
            FundingStatus.GIFT_PREPARING,
            FundingStatus.WAITING_REVEAL,
            FundingStatus.WAITING_GIFT_VERIFICATION,
        )
    }
}

package com.botem.domain.funding.service

import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.repository.ContributionRepository
import com.botem.domain.funding.repository.projection.FundingContributionReadProjection
import com.botem.domain.user.repository.UserProfileImageProjection
import com.botem.domain.user.repository.UserRepository
import java.time.LocalDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class FundingContributionReadServiceTest {

    private val contributionRepository = mock(ContributionRepository::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val service = FundingContributionReadService(contributionRepository, userRepository)

    @Test
    fun `활성 보탬과 참여자 프로필을 Projection으로 일괄 조회한다`() {
        given(contributionRepository.findActiveReadProjectionsByFundingId(FUNDING_ID)).willReturn(
            listOf(
                projection(id = 1L, participantUserId = MEMBER_ID),
                projection(id = 2L, participantUserId = null),
            ),
        )
        given(userRepository.findProfileImageProjectionsByIdIn(setOf(MEMBER_ID))).willReturn(
            listOf(TestUserProfileProjection(MEMBER_ID, PROFILE_IMAGE_URL)),
        )

        val readModel = service.readActiveContributions(FUNDING_ID)

        assertEquals(listOf(1L, 2L), readModel.contributions.map(FundingContributionReadRow::contributionId))
        assertEquals(PROFILE_IMAGE_URL, readModel.profileImageUrlOf(readModel.contributions.first()))
        assertNull(readModel.profileImageUrlOf(readModel.contributions.last()))
        verify(contributionRepository).findActiveReadProjectionsByFundingId(FUNDING_ID)
        verify(userRepository).findProfileImageProjectionsByIdIn(setOf(MEMBER_ID))
    }

    @Test
    fun `참여자 표현과 집계 규칙을 공통 모델로 제공한다`() {
        val readModel = FundingContributionReadModel(
            listOf(
                row(id = 1L, participantUserId = MEMBER_ID, amount = 10_000L),
                row(id = 2L, participantUserId = null, amount = 20_000L, status = ContributionStatus.PENDING_CONFIRMATION),
                row(id = 3L, participantUserId = MEMBER_ID, amount = 30_000L),
                row(id = 4L, participantUserId = ANOTHER_MEMBER_ID, amount = 40_000L),
            ),
        )

        assertEquals(80_000L, readModel.amountOf(ContributionStatus.AWAITING_TRANSFER))
        assertEquals(20_000L, readModel.amountOf(ContributionStatus.PENDING_CONFIRMATION))
        assertEquals(1, readModel.countOf(ContributionStatus.PENDING_CONFIRMATION))
        assertEquals(listOf(1L, 2L, 4L), readModel.firstContributionsByParticipant().map(FundingContributionReadRow::contributionId))
        assertEquals(3, readModel.participantCount())
        assertEquals(
            mapOf(1L to 1, 2L to 2, 3L to 1, 4L to 3),
            readModel.participantOrderByContributionId(),
        )
    }

    private fun projection(
        id: Long,
        participantUserId: Long?,
        amount: Long = 10_000L,
        status: ContributionStatus = ContributionStatus.AWAITING_TRANSFER,
    ): FundingContributionReadProjection =
        TestProjection(id, participantUserId, "친구$id", amount, status.name, NOW)

    private fun row(
        id: Long,
        participantUserId: Long?,
        amount: Long,
        status: ContributionStatus = ContributionStatus.AWAITING_TRANSFER,
    ): FundingContributionReadRow =
        FundingContributionReadRow(id, participantUserId, "친구$id", amount, status, NOW, null)

    private data class TestProjection(
        override val contributionId: Long,
        override val participantUserId: Long?,
        override val participantName: String,
        override val amount: Long,
        override val status: String,
        override val createdAt: LocalDateTime,
    ) : FundingContributionReadProjection

    private data class TestUserProfileProjection(
        override val userId: Long,
        override val profileImageUrl: String?,
    ) : UserProfileImageProjection

    companion object {
        private const val FUNDING_ID = 1L
        private const val MEMBER_ID = 10L
        private const val ANOTHER_MEMBER_ID = 11L
        private const val PROFILE_IMAGE_URL = "https://image.example.com/profile.jpg"
        private val NOW = LocalDateTime.of(2026, 12, 1, 12, 0)
    }
}

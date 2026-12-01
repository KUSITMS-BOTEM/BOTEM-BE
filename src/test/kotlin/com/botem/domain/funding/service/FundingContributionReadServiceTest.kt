package com.botem.domain.funding.service

import com.botem.domain.funding.entity.Contribution
import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.repository.ContributionRepository
import com.botem.domain.user.entity.User
import com.botem.domain.user.repository.UserRepository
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
    fun `활성 보탬과 참여자 프로필을 일괄 조회한다`() {
        val member = contribution(id = 1L, participantUserId = MEMBER_ID)
        val guest = contribution(id = 2L, participantUserId = null)
        given(
            contributionRepository.findAllByFundingIdAndStatusNotOrderByCreatedAtAscIdAsc(
                FUNDING_ID,
                ContributionStatus.CANCELLED,
            ),
        ).willReturn(listOf(member, guest))
        given(userRepository.findAllById(setOf(MEMBER_ID))).willReturn(
            listOf(User(kakaoId = MEMBER_ID, nickname = "하린", profileImageUrl = PROFILE_IMAGE_URL).withId(MEMBER_ID)),
        )

        val readModel = service.readActiveContributions(FUNDING_ID)

        assertEquals(listOf(member, guest), readModel.contributions)
        assertEquals(PROFILE_IMAGE_URL, readModel.profileImageUrlOf(member))
        assertNull(readModel.profileImageUrlOf(guest))
        verify(contributionRepository).findAllByFundingIdAndStatusNotOrderByCreatedAtAscIdAsc(
            FUNDING_ID,
            ContributionStatus.CANCELLED,
        )
        verify(userRepository).findAllById(setOf(MEMBER_ID))
    }

    @Test
    fun `참여자 표현과 집계 규칙을 공통 모델로 제공한다`() {
        val firstMemberContribution = contribution(id = 1L, participantUserId = MEMBER_ID, amount = 10_000L)
        val guest = contribution(
            id = 2L,
            participantUserId = null,
            amount = 20_000L,
            status = ContributionStatus.PENDING_CONFIRMATION,
        )
        val secondMemberContribution = contribution(id = 3L, participantUserId = MEMBER_ID, amount = 30_000L)
        val anotherMember = contribution(id = 4L, participantUserId = ANOTHER_MEMBER_ID, amount = 40_000L)
        val readModel = FundingContributionReadModel(
            listOf(firstMemberContribution, guest, secondMemberContribution, anotherMember),
            emptyMap(),
        )

        assertEquals(80_000L, readModel.amountOf(ContributionStatus.AWAITING_TRANSFER))
        assertEquals(20_000L, readModel.amountOf(ContributionStatus.PENDING_CONFIRMATION))
        assertEquals(1, readModel.countOf(ContributionStatus.PENDING_CONFIRMATION))
        assertEquals(listOf(1L, 2L, 4L), readModel.firstContributionsByParticipant().map(Contribution::id))
        assertEquals(3, readModel.participantCount())
        assertEquals(
            mapOf(1L to 1, 2L to 2, 3L to 1, 4L to 3),
            readModel.participantOrderByContributionId(),
        )
    }

    private fun contribution(
        id: Long,
        participantUserId: Long?,
        amount: Long = 10_000L,
        status: ContributionStatus = ContributionStatus.AWAITING_TRANSFER,
    ): Contribution =
        Contribution(
            fundingId = FUNDING_ID,
            participantUserId = participantUserId,
            participantName = "친구$id",
            amount = amount,
            status = status,
            guestPasswordHash = null,
        ).withId(id)

    private fun Contribution.withId(id: Long): Contribution = apply {
        javaClass.getDeclaredField("id").apply {
            isAccessible = true
            set(this@withId, id)
        }
    }

    private fun User.withId(id: Long): User = apply {
        javaClass.getDeclaredField("id").apply {
            isAccessible = true
            set(this@withId, id)
        }
    }

    companion object {
        private const val FUNDING_ID = 1L
        private const val MEMBER_ID = 10L
        private const val ANOTHER_MEMBER_ID = 11L
        private const val PROFILE_IMAGE_URL = "https://image.example.com/profile.jpg"
    }
}

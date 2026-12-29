package com.botem.domain.funding.service

import com.botem.domain.funding.entity.Contribution
import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.entity.GuestContributionAccessAttempt
import com.botem.domain.funding.exception.FundingErrorCode
import com.botem.domain.funding.repository.GuestContributionAccessAttemptRepository
import com.botem.global.exception.BusinessException
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.test.util.ReflectionTestUtils.setField
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GuestContributionPasswordVerifierTest {

    private val accessAttemptRepository = mock(GuestContributionAccessAttemptRepository::class.java)
    private val clock = MutableClock(Instant.parse("2026-11-18T03:00:00Z"))
    private val verifier = GuestContributionPasswordVerifier(accessAttemptRepository, clock)

    @Test
    fun `잠금 전 후보가 없으면 더미 해시를 검증하고 실패 이력은 건드리지 않는다`() {
        val encoder = CountingPasswordEncoder()
        setField(verifier, "passwordEncoder", encoder)

        assertNull(verifier.matchCandidate("1234", emptyList()))

        assertEquals(1, encoder.matchesCount)
        verifyNoInteractions(accessAttemptRepository)
    }

    @Test
    fun `잠금 전 검증은 해시가 없는 후보를 건너뛰고 비밀번호가 맞는 보탬을 찾는다`() {
        val first = contribution(CONTRIBUTION_ID, "1111")
        val second = contribution(OTHER_CONTRIBUTION_ID, "2222")

        val matchedId = verifier.matchCandidate(
            "2222",
            listOf(1L to null, first.id to first.guestPasswordHash, second.id to second.guestPasswordHash),
        )

        assertEquals(OTHER_CONTRIBUTION_ID, matchedId)
        verifyNoInteractions(accessAttemptRepository)
    }

    @Test
    fun `잠금 전 후보의 비밀번호가 모두 다르면 이력 저장 없이 일치하지 않음을 반환한다`() {
        val contribution = contribution(CONTRIBUTION_ID, "1234")

        assertNull(verifier.matchCandidate("9999", listOf(1L to null, contribution.id to contribution.guestPasswordHash)))

        verifyNoInteractions(accessAttemptRepository)
    }

    @Test
    fun `잠금 후 일치하는 보탬이 없으면 현재 후보별 실패 횟수를 기록한다`() {
        val first = contribution(CONTRIBUTION_ID, "1111")
        val second = contribution(OTHER_CONTRIBUTION_ID, "2222")
        given(accessAttemptRepository.save(any(GuestContributionAccessAttempt::class.java))).willAnswer { it.arguments[0] }

        assertError(FundingErrorCode.CONTRIBUTION_PASSWORD_MISMATCH) {
            verifier.finishAuthentication(null, listOf(first, second))
        }

        val captured = ArgumentCaptor.forClass(GuestContributionAccessAttempt::class.java)
        verify(accessAttemptRepository, times(2)).save(captured.capture())
        assertEquals(setOf(CONTRIBUTION_ID, OTHER_CONTRIBUTION_ID), captured.allValues.map { it.contributionId }.toSet())
        assertEquals(listOf(1, 1), captured.allValues.map { it.failedCount })
    }

    @Test
    fun `잠금 후 일치한 보탬에 실패 이력이 없으면 그대로 반환한다`() {
        val contribution = contribution(CONTRIBUTION_ID, "1234")

        assertEquals(contribution, verifier.finishAuthentication(CONTRIBUTION_ID, listOf(contribution)))

        verify(accessAttemptRepository).findByContributionIdForUpdate(CONTRIBUTION_ID)
        verify(accessAttemptRepository, never()).save(any(GuestContributionAccessAttempt::class.java))
        verify(accessAttemptRepository, never()).delete(any(GuestContributionAccessAttempt::class.java))
    }

    @Test
    fun `등록되지 않은 이름은 실패 이력을 만들지 않는다`() {
        assertError(FundingErrorCode.CONTRIBUTION_PASSWORD_MISMATCH) {
            verifier.authenticate("1234", emptyList())
        }

        verifyNoInteractions(accessAttemptRepository)
    }

    @Test
    fun `등록된 보탬은 다섯 번 실패하면 잠기고 10분 뒤 올바른 비밀번호로 접근할 수 있다`() {
        val contribution = contribution(CONTRIBUTION_ID, "1234")
        val attempt = GuestContributionAccessAttempt(CONTRIBUTION_ID)
        var saved = false
        given(accessAttemptRepository.findByContributionIdForUpdate(CONTRIBUTION_ID))
            .willAnswer { if (saved) attempt else null }
        given(accessAttemptRepository.save(any(GuestContributionAccessAttempt::class.java))).willAnswer {
            saved = true
            attempt
        }

        repeat(GuestContributionAccessAttempt.MAX_FAILURES) {
            assertError(FundingErrorCode.CONTRIBUTION_PASSWORD_MISMATCH) {
                verifier.authenticate("0000", listOf(contribution))
            }
        }
        assertNotNull(attempt.lockedUntil)
        assertError(FundingErrorCode.CONTRIBUTION_PASSWORD_LOCKED) {
            verifier.authenticate("0000", listOf(contribution))
        }
        assertError(FundingErrorCode.CONTRIBUTION_PASSWORD_LOCKED) {
            verifier.authenticate("1234", listOf(contribution))
        }

        clock.advance(GuestContributionAccessAttempt.LOCK_DURATION.plusSeconds(1))
        assertEquals(contribution, verifier.authenticate("1234", listOf(contribution)))
        verify(accessAttemptRepository).delete(attempt)
    }

    @Test
    fun `같은 이름의 기존 보탬 중 인증된 보탬의 실패 이력만 삭제한다`() {
        val first = contribution(CONTRIBUTION_ID, "1111")
        val second = contribution(OTHER_CONTRIBUTION_ID, "2222")
        val firstAttempt = GuestContributionAccessAttempt(CONTRIBUTION_ID).also { it.recordFailure(NOW) }
        val secondAttempt = GuestContributionAccessAttempt(OTHER_CONTRIBUTION_ID).also { it.recordFailure(NOW) }
        given(accessAttemptRepository.findByContributionIdForUpdate(OTHER_CONTRIBUTION_ID)).willReturn(secondAttempt)

        assertEquals(second, verifier.authenticate("2222", listOf(first, second)))

        verify(accessAttemptRepository).delete(secondAttempt)
        verify(accessAttemptRepository, never()).delete(firstAttempt)
    }

    @Test
    fun `취소할 보탬의 실패 이력이 있으면 삭제한다`() {
        val attempt = GuestContributionAccessAttempt(CONTRIBUTION_ID)
        given(accessAttemptRepository.findByContributionIdForUpdate(CONTRIBUTION_ID)).willReturn(attempt)

        verifier.clear(CONTRIBUTION_ID)

        verify(accessAttemptRepository).delete(attempt)
    }

    @Test
    fun `취소할 보탬의 실패 이력이 없어도 정상 처리한다`() {
        given(accessAttemptRepository.findByContributionIdForUpdate(CONTRIBUTION_ID)).willReturn(null)

        verifier.clear(CONTRIBUTION_ID)

        verify(accessAttemptRepository, never()).delete(any(GuestContributionAccessAttempt::class.java))
    }

    private fun contribution(id: Long, password: String) = Contribution(
        fundingId = FUNDING_ID,
        participantUserId = null,
        participantName = "민지",
        amount = 10_000L,
        status = ContributionStatus.AWAITING_TRANSFER,
        guestPasswordHash = BCryptPasswordEncoder().encode(password),
        requestKey = "request-$id",
    ).also { setField(it, "id", id) }

    private fun assertError(errorCode: FundingErrorCode, block: () -> Unit) {
        val exception = assertFailsWith<BusinessException>(block = block)
        assertEquals(errorCode, exception.errorCode)
    }

    private class MutableClock(
        private var current: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = current

        fun advance(duration: Duration) {
            current = current.plus(duration)
        }
    }

    private class CountingPasswordEncoder : BCryptPasswordEncoder() {
        var matchesCount = 0

        override fun matchesNonNull(rawPassword: String, encodedPassword: String): Boolean {
            matchesCount++
            return super.matchesNonNull(rawPassword, encodedPassword)
        }
    }

    companion object {
        private const val FUNDING_ID = 12L
        private const val CONTRIBUTION_ID = 31L
        private const val OTHER_CONTRIBUTION_ID = 32L
        private val NOW = java.time.LocalDateTime.of(2026, 11, 18, 12, 0)
    }
}

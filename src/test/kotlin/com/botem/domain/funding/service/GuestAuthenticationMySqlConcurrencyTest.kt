package com.botem.domain.funding.service

import com.botem.domain.account.entity.Bank
import com.botem.domain.funding.dto.request.AccessGuestContributionRequest
import com.botem.domain.funding.dto.request.UpdateGuestContributionRequest
import com.botem.domain.funding.entity.Contribution
import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.entity.Funding
import com.botem.domain.funding.entity.FundingPayoutAccountSnapshot
import com.botem.domain.funding.entity.FundingProductSnapshot
import com.botem.domain.funding.exception.FundingErrorCode
import com.botem.domain.funding.repository.ContributionRepository
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.funding.repository.GuestContributionAccessAttemptRepository
import com.botem.domain.user.entity.User
import com.botem.domain.user.repository.UserRepository
import com.botem.global.config.JpaAuditingConfig
import com.botem.global.exception.BusinessException
import com.botem.global.file.FileUrlResolver
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.doAnswer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.mysql.MySQLContainer

// 트랜잭션 경합은 실제 MySQL의 독립 커넥션·커밋으로 검증한다.
@Tag("migration")
@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
@Import(JpaAuditingConfig::class, GuestContributionService::class, GuestContributionPasswordVerifier::class, GuestAuthenticationMySqlConcurrencyTest.Config::class)
@TestPropertySource(properties = ["spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate", "spring.datasource.driver-class-name=", "spring.datasource.hikari.maximum-pool-size=12"])
class GuestAuthenticationMySqlConcurrencyTest {
    @Autowired private lateinit var service: GuestContributionService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var fundings: FundingRepository
    @Autowired private lateinit var contributions: ContributionRepository
    @Autowired private lateinit var attempts: GuestContributionAccessAttemptRepository
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var transactions: TransactionTemplate
    @MockitoBean private lateinit var tokens: GuestContributionAccessTokenProvider
    @MockitoBean private lateinit var attachments: RollingPaperAttachmentService
    @MockitoBean private lateinit var fileUrlResolver: FileUrlResolver
    @MockitoSpyBean private lateinit var verifier: GuestContributionPasswordVerifier

    private lateinit var funding: Funding
    private lateinit var contribution: Contribution

    @BeforeEach
    fun setUp() {
        val owner = users.saveAndFlush(User(kakaoId = System.nanoTime(), nickname = "측정 회원", profileImageUrl = null))
        val now = LocalDateTime.now()
        funding = fundings.saveAndFlush(Funding.createBirthday(
            ownerId = owner.id, targetAmount = 100_000L, deadline = now.plusDays(3), story = "동시성 테스트", promise = null,
            product = FundingProductSnapshot(null, "상품", "https://example.com/image", 100_000L, "https://example.com/item"),
            payoutAccount = FundingPayoutAccountSnapshot(null, Bank.KAKAO_BANK, "synthetic", "회원"), now = now,
        ))
        contribution = contributions.saveAndFlush(Contribution(
            funding.id, null, NAME, 10_000L, ContributionStatus.AWAITING_TRANSFER, BCryptPasswordEncoder().encode(PASSWORD),
        ))
        given(tokens.issue(anyLong(), anyLong()))
            .willReturn(IssuedGuestContributionAccessToken(TOKEN, Instant.parse("2030-01-01T00:00:00Z")))
        given(tokens.parse(TOKEN)).willReturn(GuestContributionAccessPrincipal(funding.id, contribution.id))
    }

    @Test
    fun `같은 보탬에 실패 요청이 동시에 들어와도 다섯 번째에 잠기고 이후 요청은 거절된다`() {
        val start = CountDownLatch(1)
        val ready = CountDownLatch(7)
        val executor = Executors.newFixedThreadPool(7)
        val errors = try {
            val futures = (1..7).map {
                executor.submit<FundingErrorCode> {
                    ready.countDown()
                    check(start.await(10, TimeUnit.SECONDS))
                    try {
                        service.access(funding.id, AccessGuestContributionRequest(NAME, "9999"))
                        error("틀린 비밀번호가 허용됨")
                    } catch (exception: BusinessException) {
                        exception.errorCode as FundingErrorCode
                    }
                }
            }
            check(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            futures.map { it.get(30, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }

        assertEquals(5, errors.count { it == FundingErrorCode.CONTRIBUTION_PASSWORD_MISMATCH })
        assertEquals(2, errors.count { it == FundingErrorCode.CONTRIBUTION_PASSWORD_LOCKED })
        val attempt = attempts.findAll().single { it.contributionId == contribution.id }
        assertEquals(0, attempt.failedCount)
        assertNotNull(attempt.lockedUntil)
        val correctPasswordResult = runCatching { service.access(funding.id, AccessGuestContributionRequest(NAME, PASSWORD)) }
        assertEquals(FundingErrorCode.CONTRIBUTION_PASSWORD_LOCKED, (correctPasswordResult.exceptionOrNull() as BusinessException).errorCode)
    }

    @Test
    fun `인증 계산 중 보탬이 취소되면 이전 후보로 인증하지 않는다`() {
        val result = raceAuthentication { service.cancel(funding.id, TOKEN) }

        assertEquals(FundingErrorCode.CONTRIBUTION_PASSWORD_MISMATCH, result.errorCode)
        assertEquals(ContributionStatus.CANCELLED, contributions.findById(contribution.id).orElseThrow().status)
        assertNull(attempts.findAll().firstOrNull { it.contributionId == contribution.id })
    }

    @Test
    fun `인증 계산 중 이름이 바뀌면 이전 이름으로 인증하지 않는다`() {
        val result = raceAuthentication {
            service.update(funding.id, TOKEN, UpdateGuestContributionRequest("새 이름", message = "축하해", paperTemplateCode = "BLUE_DOT_GRID"))
        }

        assertEquals(FundingErrorCode.CONTRIBUTION_PASSWORD_MISMATCH, result.errorCode)
        assertEquals("새 이름", contributions.findById(contribution.id).orElseThrow().participantName)
        assertNull(attempts.findAll().firstOrNull { it.contributionId == contribution.id })
    }

    @Test
    fun `인증 계산 중 펀딩이 취소되면 접근을 거절한다`() {
        val result = raceAuthentication {
            // 별도 트랜잭션에서 상태 변경이 커밋된 뒤 인증을 재개한다.
            transactions.executeWithoutResult {
                assertEquals(1, jdbc.update("UPDATE fundings SET status = 'CANCELLED' WHERE id = ?", funding.id))
            }
        }

        assertEquals(FundingErrorCode.FUNDING_NOT_FOUND, result.errorCode)
    }

    private fun raceAuthentication(change: () -> Unit): BusinessException {
        val matched = CountDownLatch(1)
        val resume = CountDownLatch(1)
        doAnswer { invocation ->
            val result = invocation.callRealMethod()
            matched.countDown()
            check(resume.await(15, TimeUnit.SECONDS))
            result
        }.`when`(verifier).matchCandidate(anyString(), anyList())
        val executor = Executors.newSingleThreadExecutor()
        try {
            val future = executor.submit<BusinessException> {
                try {
                    service.access(funding.id, AccessGuestContributionRequest(NAME, PASSWORD))
                    error("변경된 후보로 인증 성공")
                } catch (exception: BusinessException) {
                    exception
                }
            }
            check(matched.await(15, TimeUnit.SECONDS))
            change()
            resume.countDown()
            return future.get(30, TimeUnit.SECONDS)
        } finally {
            resume.countDown()
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    @TestConfiguration
    class Config { @Bean fun clock(): Clock = Clock.systemDefaultZone() }

    companion object {
        private const val NAME = "비회원"
        private const val PASSWORD = "1234"
        private const val TOKEN = "test-token"
        @Container @ServiceConnection @JvmStatic
        val mysql: MySQLContainer = MySQLContainer("mysql:8.4")
    }
}

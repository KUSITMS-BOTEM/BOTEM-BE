package com.botem.domain.funding.performance

import benchmark.guest.BaselineGuestContributionPasswordVerifier
import benchmark.guest.BaselineGuestContributionService
import com.botem.domain.account.entity.Bank
import com.botem.domain.funding.dto.request.AccessGuestContributionRequest
import com.botem.domain.funding.entity.Contribution
import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.entity.Funding
import com.botem.domain.funding.entity.FundingPayoutAccountSnapshot
import com.botem.domain.funding.entity.FundingProductSnapshot
import com.botem.domain.funding.repository.ContributionRepository
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.funding.service.GuestContributionAccessTokenProvider
import com.botem.domain.funding.service.GuestContributionPasswordVerifier
import com.botem.domain.funding.service.GuestContributionService
import com.botem.domain.funding.service.IssuedGuestContributionAccessToken
import com.botem.domain.funding.service.RollingPaperAttachmentService
import com.botem.domain.user.entity.User
import com.botem.domain.user.repository.UserRepository
import com.botem.global.config.JpaAuditingConfig
import com.botem.global.file.FileUrlResolver
import com.zaxxer.hikari.HikariDataSource
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.math.ceil
import kotlin.test.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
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
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.mysql.MySQLContainer

@Tag("performance")
@EnabledIfEnvironmentVariable(named = "GUEST_AUTH_PAIRED_ENABLED", matches = "true")
@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
@Import(
    JpaAuditingConfig::class, GuestContributionService::class, GuestContributionPasswordVerifier::class,
    BaselineGuestContributionService::class, BaselineGuestContributionPasswordVerifier::class,
    GuestAuthenticationPairedPerformanceTest.Config::class,
)
@TestPropertySource(properties = ["spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate", "spring.datasource.driver-class-name=", "spring.datasource.hikari.maximum-pool-size=12"])
class GuestAuthenticationPairedPerformanceTest {
    @Autowired private lateinit var baseline: BaselineGuestContributionService
    @Autowired private lateinit var improved: GuestContributionService
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var fundings: FundingRepository
    @Autowired private lateinit var contributions: ContributionRepository
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var dataSource: DataSource
    @MockitoBean private lateinit var tokenProvider: GuestContributionAccessTokenProvider
    @MockitoBean private lateinit var attachmentService: RollingPaperAttachmentService
    @MockitoBean private lateinit var fileUrlResolver: FileUrlResolver

    @Test
    fun `원래 구현과 개선안의 인증을 같은 환경에서 교대 측정한다`() {
        given(tokenProvider.issue(anyLong(), anyLong()))
            .willReturn(IssuedGuestContributionAccessToken("synthetic-token", Instant.parse("2030-01-01T00:00:00Z")))
        val owner = users.saveAndFlush(User(kakaoId = 361L, nickname = "합성 회원", profileImageUrl = null))
        val now = LocalDateTime.now()
        val fundingList = (0..MAX_REQUESTS).map {
            fundings.saveAndFlush(Funding.createBirthday(
                ownerId = owner.id, targetAmount = 100_000L, deadline = now.plusDays(3), story = "측정", promise = null,
                product = FundingProductSnapshot(null, "합성 상품", "https://example.com/image", 100_000L, "https://example.com/item"),
                payoutAccount = FundingPayoutAccountSnapshot(null, Bank.KAKAO_BANK, "synthetic", "합성"), now = now,
            ))
        }
        val hash = BCryptPasswordEncoder().encode(PASSWORD)
        contributions.saveAllAndFlush((0 until MAX_REQUESTS).map { index ->
            Contribution(fundingList.first().id, null, "guest$index", 10_000L, ContributionStatus.AWAITING_TRANSFER, hash)
        } + fundingList.drop(1).mapIndexed { index, funding ->
            Contribution(funding.id, null, "guest$index", 10_000L, ContributionStatus.AWAITING_TRANSFER, hash)
        })
        val concentrated = (0 until MAX_REQUESTS).map { index -> fundingList.first().id to "guest$index" }
        val distributed = fundingList.drop(1).mapIndexed { index, funding -> funding.id to "guest$index" }
        val scenarios = listOf(
            Scenario("concentrated", concentrated.take(32)), Scenario("distributed", distributed.take(32)),
            Scenario("concentrated", concentrated), Scenario("distributed", distributed),
        )
        listOf("baseline", "improved").forEach { variant ->
            measure(variant, "warmup-concentrated", concentrated.take(8), 0, 0)
            measure(variant, "warmup-distributed", distributed.take(8), 0, 0)
        }
        repeat(PAIRS) { index ->
            val pair = index + 1
            val variants = if (index % 4 == 0 || index % 4 == 3) listOf("baseline", "improved") else listOf("improved", "baseline")
            val ordered = if (index % 2 == 0) scenarios else scenarios.reversed()
            ordered.forEach { scenario ->
                variants.forEachIndexed { order, variant -> measure(variant, scenario.name, scenario.requests, pair, order + 1) }
            }
        }
    }

    private fun measure(variant: String, scenario: String, requests: List<Pair<Long, String>>, pair: Int, order: Int) {
        val before = lockMetrics()
        val start = CountDownLatch(1)
        val ready = CountDownLatch(requests.size)
        val workers = Executors.newFixedThreadPool(requests.size)
        val sampler = Executors.newSingleThreadScheduledExecutor()
        val pool = dataSource.unwrap(HikariDataSource::class.java).hikariPoolMXBean
        val maxActive = AtomicInteger()
        val maxPending = AtomicInteger()
        val results: List<Outcome>
        val elapsedNanos: Long
        try {
            val futures = requests.map { (fundingId, participantName) -> workers.submit<Outcome> {
                ready.countDown()
                check(start.await(30, TimeUnit.SECONDS))
                val begin = System.nanoTime()
                val error = try {
                    val request = AccessGuestContributionRequest(participantName, PASSWORD)
                    val response = if (variant == "baseline") baseline.access(fundingId, request) else improved.access(fundingId, request)
                    check(response.participantName == participantName && response.accessToken == "synthetic-token") {
                        "인증 응답이 요청한 보탬과 일치하지 않습니다."
                    }
                    null
                } catch (e: Exception) { e.javaClass.simpleName }
                Outcome((System.nanoTime() - begin) / 1_000_000.0, error)
            } }
            check(ready.await(30, TimeUnit.SECONDS))
            sampler.scheduleAtFixedRate({
                maxActive.accumulateAndGet(pool.activeConnections, ::maxOf)
                maxPending.accumulateAndGet(pool.threadsAwaitingConnection, ::maxOf)
            }, 0, 10, TimeUnit.MILLISECONDS)
            val begin = System.nanoTime()
            start.countDown()
            results = futures.map { it.get(60, TimeUnit.SECONDS) }
            elapsedNanos = System.nanoTime() - begin
        } finally {
            start.countDown()
            sampler.shutdownNow()
            workers.shutdownNow()
        }
        val after = lockMetrics()
        val errors = results.mapNotNull { it.error }
        val durations = results.filter { it.error == null }.map { it.durationMs }.sorted()
        check(durations.isNotEmpty()) { "모든 인증 요청 실패: $errors" }
        println("PAIRED_AUTH pair=$pair order=$order variant=$variant scenario=$scenario requests=${requests.size} errors=${errors.size} " +
            "throughputPerSecond=${durations.size / (elapsedNanos / 1_000_000_000.0)} " +
            "p50Ms=${percentile(durations, 0.50)} p95Ms=${percentile(durations, 0.95)} p99Ms=${percentile(durations, 0.99)} " +
            "rowLockWaits=${after.first - before.first} rowLockTimeMs=${after.second - before.second} " +
            "poolMaxActive=${maxActive.get()} poolMaxPending=${maxPending.get()} rawMs=$durations")
        assertEquals(0, errors.size, "실패가 있으면 비교를 중단합니다: $errors")
    }

    private fun percentile(sorted: List<Double>, fraction: Double) = sorted[ceil(sorted.size * fraction).toInt() - 1]
    private fun lockMetrics(): Pair<Long, Long> {
        val values = jdbc.queryForList("SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_row_lock_waits', 'Innodb_row_lock_time')")
            .associate { it["Variable_name"].toString() to it["Value"].toString().toLong() }
        return checkNotNull(values["Innodb_row_lock_waits"]) to checkNotNull(values["Innodb_row_lock_time"])
    }
    private data class Scenario(val name: String, val requests: List<Pair<Long, String>>)
    private data class Outcome(val durationMs: Double, val error: String?)
    @TestConfiguration class Config { @Bean fun clock(): Clock = Clock.systemDefaultZone() }
    companion object {
        private const val MAX_REQUESTS = 100
        private const val PAIRS = 6
        private const val PASSWORD = "1234"
        @Container @ServiceConnection @JvmStatic val mysql: MySQLContainer = MySQLContainer("mysql:8.4")
    }
}

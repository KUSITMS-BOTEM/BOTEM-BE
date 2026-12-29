package com.botem.domain.funding.performance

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
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.Semaphore
import java.lang.management.ManagementFactory
import org.springframework.test.util.ReflectionTestUtils
import javax.sql.DataSource
import com.zaxxer.hikari.HikariDataSource
import kotlin.math.ceil
import kotlin.test.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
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

// HTTP를 거치지 않고 서비스 트랜잭션과 MySQL 잠금 경합을 측정한다. 숫자는 CI 합격 기준이 아니다.
@Tag("performance")
@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
@Import(JpaAuditingConfig::class, GuestContributionService::class, GuestContributionPasswordVerifier::class, GuestAuthenticationPerformanceTest.Config::class)
@TestPropertySource(properties = ["spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate", "spring.datasource.driver-class-name=", "spring.datasource.hikari.maximum-pool-size=12"])
class GuestAuthenticationPerformanceTest {
    @Autowired private lateinit var service: GuestContributionService
    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var fundingRepository: FundingRepository
    @Autowired private lateinit var contributionRepository: ContributionRepository
    @Autowired private lateinit var jdbc: JdbcTemplate
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var verifier: GuestContributionPasswordVerifier
    @MockitoBean private lateinit var tokenProvider: GuestContributionAccessTokenProvider
    @MockitoBean private lateinit var attachmentService: RollingPaperAttachmentService
    @MockitoBean private lateinit var fileUrlResolver: FileUrlResolver

    @Test
    fun `동일 펀딩 집중과 펀딩 분산의 비회원 인증 성능을 측정한다`() {
        // 이 제한은 성능 실험 전용이며 실제 인증 정책을 바꾸지 않는다.
        val limit = System.getenv("GUEST_BCRYPT_LIMIT")?.let { value ->
            value.toInt().also { require(it > 0) { "GUEST_BCRYPT_LIMIT은 1 이상이어야 합니다." } }
        }
        val measuredEncoder = MeasuredEncoder(limit)
        ReflectionTestUtils.setField(verifier, "passwordEncoder", measuredEncoder)
        given(tokenProvider.issue(anyLong(), anyLong()))
            .willReturn(IssuedGuestContributionAccessToken("synthetic-token", Instant.parse("2030-01-01T00:00:00Z")))
        val owner = userRepository.saveAndFlush(User(kakaoId = 361L, nickname = "측정용", profileImageUrl = null))
        val now = LocalDateTime.now()
        val fundings = (0..MAX_CONCURRENCY).map {
            fundingRepository.saveAndFlush(
                Funding.createBirthday(
                    ownerId = owner.id, targetAmount = 100_000L, deadline = now.plusDays(3),
                    story = "성능 측정", promise = null,
                    product = FundingProductSnapshot(null, "측정 상품", "https://example.com/image", 100_000L, "https://example.com/item"),
                    payoutAccount = FundingPayoutAccountSnapshot(null, Bank.KAKAO_BANK, "synthetic", "측정"), now = now,
                ),
            )
        }
        val hash = BCryptPasswordEncoder().encode(PASSWORD)
        contributionRepository.saveAllAndFlush((0 until MAX_CONCURRENCY).map { index ->
            Contribution(fundings.first().id, null, "guest$index", 10_000L, ContributionStatus.AWAITING_TRANSFER, hash)
        })
        contributionRepository.saveAllAndFlush(fundings.drop(1).mapIndexed { index, funding ->
            Contribution(funding.id, null, "guest$index", 10_000L, ContributionStatus.AWAITING_TRANSFER, hash)
        })

        val concentrated = (0 until MAX_CONCURRENCY).map { index -> fundings.first().id to "guest$index" }
        val distributed = fundings.drop(1).mapIndexed { index, funding -> funding.id to "guest$index" }
        measure(concentrated.take(8), "warmup-concentrated", 0, measuredEncoder)
        measure(distributed.take(8), "warmup-distributed", 0, measuredEncoder)
        repeat(ROUNDS) { round ->
            val levels = if (round % 2 == 0) CONCURRENCY_LEVELS else CONCURRENCY_LEVELS.reversed()
            levels.forEach { concurrency ->
                val scenarios = if (round % 2 == 0) listOf("concentrated" to concentrated, "distributed" to distributed)
                else listOf("distributed" to distributed, "concentrated" to concentrated)
                scenarios.forEach { (name, requests) -> measure(requests.take(concurrency), name, round + 1, measuredEncoder) }
            }
        }
    }

    private fun measure(requests: List<Pair<Long, String>>, scenario: String, round: Int, encoder: MeasuredEncoder) {
        encoder.reset()
        val cpuBefore = (ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).processCpuTime
        val before = lockMetrics()
        val ready = CountDownLatch(requests.size)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(requests.size)
        val pool = dataSource.unwrap(HikariDataSource::class.java).hikariPoolMXBean
        val maxPending = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val monitor = Executors.newSingleThreadScheduledExecutor()
        val roundStart: Long
        val outcomes: List<Outcome>
        try {
            val tasks = requests.map { (fundingId, name) ->
                executor.submit<Outcome> {
                    ready.countDown()
                    check(start.await(30, TimeUnit.SECONDS))
                    val begin = System.nanoTime()
                    val error = try {
                        service.access(fundingId, AccessGuestContributionRequest(name, PASSWORD))
                        null
                    } catch (exception: Exception) {
                        exception.javaClass.simpleName
                    }
                    Outcome((System.nanoTime() - begin) / 1_000_000.0, error)
                }
            }
            check(ready.await(30, TimeUnit.SECONDS))
            monitor.scheduleAtFixedRate({
                maxPending.accumulateAndGet(pool.threadsAwaitingConnection, ::maxOf)
                maxActive.accumulateAndGet(pool.activeConnections, ::maxOf)
            }, 0, 10, TimeUnit.MILLISECONDS)
            roundStart = System.nanoTime()
            start.countDown()
            outcomes = tasks.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            monitor.shutdownNow()
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
        val wallSeconds = (System.nanoTime() - roundStart) / 1_000_000_000.0
        val after = lockMetrics()
        val durations = outcomes.filter { it.error == null }.map { it.durationMs }
        val errors = outcomes.mapNotNull { it.error }
        if (durations.isEmpty()) {
            error("모든 인증 요청 실패: scenario=$scenario round=$round errors=$errors")
        }
        val sorted = durations.sorted()
        println("GUEST_AUTH_MEASUREMENT scenario=$scenario round=$round requests=${outcomes.size} errors=${errors.size} errorTypes=$errors " +
            "throughputPerSecond=${durations.size / wallSeconds} p50Ms=${percentile(sorted, 0.50)} " +
            "p95Ms=${percentile(sorted, 0.95)} p99Ms=${percentile(sorted, 0.99)} " +
            "rowLockWaits=${after.first - before.first} rowLockTimeMs=${after.second - before.second} " +
            "poolMaxActive=${maxActive.get()} poolMaxPending=${maxPending.get()} rawMs=$durations")
        val cpuAfter = (ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).processCpuTime
        println("BCRYPT_MEASUREMENT scenario=$scenario round=$round requests=${requests.size} limit=${encoder.limit ?: 0} " +
            "calls=${encoder.calls.get()} peakActive=${encoder.peak.get()} cpuSupported=${encoder.cpuSupported} " +
            "bcryptThreadCpuMs=${encoder.threadCpu.get() / 1_000_000.0} bcryptWallSumMs=${encoder.wall.get() / 1_000_000.0} " +
            "gateWaitSumMs=${encoder.wait.get() / 1_000_000.0} jvmCpuMs=${(cpuAfter - cpuBefore) / 1_000_000.0}")
        assertEquals(0, errors.size, "인증 실패가 있으면 성능 비교를 중단합니다: $errors")
    }

    private class MeasuredEncoder(val limit: Int?) : BCryptPasswordEncoder() {
        private val semaphore = limit?.let { Semaphore(it, true) }
        private val threadBean = ManagementFactory.getThreadMXBean()
        val cpuSupported = threadBean.isCurrentThreadCpuTimeSupported
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val calls = AtomicInteger()
        val threadCpu = AtomicLong()
        val wall = AtomicLong()
        val wait = AtomicLong()
        init { if (cpuSupported && !threadBean.isThreadCpuTimeEnabled) threadBean.isThreadCpuTimeEnabled = true }
        fun reset() { check(active.get() == 0); peak.set(0); calls.set(0); threadCpu.set(0); wall.set(0); wait.set(0) }
        override fun matchesNonNull(rawPassword: String, encodedPassword: String): Boolean {
            val waitStart = System.nanoTime()
            semaphore?.acquire()
            wait.addAndGet(System.nanoTime() - waitStart)
            val nowActive = active.incrementAndGet()
            peak.accumulateAndGet(nowActive, ::maxOf)
            val start = System.nanoTime()
            val cpu = if (cpuSupported) threadBean.currentThreadCpuTime else 0L
            try { return super.matchesNonNull(rawPassword, encodedPassword) } finally {
                if (cpuSupported) threadCpu.addAndGet(threadBean.currentThreadCpuTime - cpu)
                wall.addAndGet(System.nanoTime() - start)
                calls.incrementAndGet()
                active.decrementAndGet()
                semaphore?.release()
            }
        }
    }

    private fun percentile(sorted: List<Double>, fraction: Double) = sorted[ceil(sorted.size * fraction).toInt() - 1]

    private data class Outcome(val durationMs: Double, val error: String?)

    private fun lockMetrics(): Pair<Long, Long> {
        val values = jdbc.queryForList("SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_row_lock_waits', 'Innodb_row_lock_time')")
            .associate { it["Variable_name"].toString() to it["Value"].toString().toLong() }
        return checkNotNull(values["Innodb_row_lock_waits"]) to checkNotNull(values["Innodb_row_lock_time"])
    }

    @TestConfiguration
    class Config {
        @Bean fun clock(): Clock = Clock.systemDefaultZone()
    }

    companion object {
        private val CONCURRENCY_LEVELS = listOf(8, 16, 32, 64, 100)
        private const val MAX_CONCURRENCY = 100
        private const val ROUNDS = 13
        private const val PASSWORD = "1234"
        @Container @ServiceConnection @JvmStatic
        val mysql: MySQLContainer = MySQLContainer("mysql:8.4")
    }
}

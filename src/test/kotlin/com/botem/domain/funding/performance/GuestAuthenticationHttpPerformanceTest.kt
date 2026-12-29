package com.botem.domain.funding.performance

import com.botem.domain.account.entity.Bank
import com.botem.domain.funding.entity.Contribution
import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.entity.Funding
import com.botem.domain.funding.entity.FundingPayoutAccountSnapshot
import com.botem.domain.funding.entity.FundingProductSnapshot
import com.botem.domain.funding.repository.ContributionRepository
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.funding.service.GuestContributionPasswordVerifier
import com.botem.domain.user.entity.User
import com.botem.domain.user.repository.UserRepository
import com.zaxxer.hikari.HikariDataSource
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.TestPropertySource
import org.springframework.test.util.ReflectionTestUtils
import org.testcontainers.containers.GenericContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.mysql.MySQLContainer

// 운영·dev를 호출하지 않는다. 실제 HTTP 스택과 격리된 합성 MySQL·Redis를 사용한다.
@Tag("performance")
@EnabledIfEnvironmentVariable(named = "GUEST_HTTP_ENABLED", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = [
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.datasource.driver-class-name=",
    "spring.datasource.hikari.maximum-pool-size=12",
])
class GuestAuthenticationHttpPerformanceTest {
    @LocalServerPort private var port: Int = 0
    @Autowired private lateinit var users: UserRepository
    @Autowired private lateinit var fundings: FundingRepository
    @Autowired private lateinit var contributions: ContributionRepository
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var passwordVerifier: GuestContributionPasswordVerifier

    @Test
    fun `일정 도착률에서 인증과 공개 상세 HTTP를 동시에 측정한다`() {
        val limit = System.getenv("GUEST_BCRYPT_LIMIT")?.takeIf { it.isNotBlank() }
            ?.let { it.toInt().also { value -> require(value > 0) } }
        if (limit != null) ReflectionTestUtils.setField(passwordVerifier, "passwordEncoder", LimitedEncoder(limit))
        val outputDir = Path.of(System.getenv("GUEST_HTTP_OUTPUT_DIR") ?: error("GUEST_HTTP_OUTPUT_DIR 필요"))
        Files.createDirectories(outputDir)
        val script = Path.of(System.getProperty("user.dir"), "loadtest/k6/guest-auth-http-arrival.js").toAbsolutePath()
        require(Files.exists(script))

        val owner = users.saveAndFlush(User(kakaoId = 361361L, nickname = "합성 회원", profileImageUrl = null))
        val now = LocalDateTime.now()
        fun makeFunding(): Funding = fundings.saveAndFlush(Funding.createBirthday(
            ownerId = owner.id, targetAmount = 100_000L, deadline = now.plusDays(3), story = "로컬 부하 실험", promise = null,
            product = FundingProductSnapshot(null, "합성 상품", "https://example.com/image", 100_000L, "https://example.com/item"),
            payoutAccount = FundingPayoutAccountSnapshot(null, Bank.KAKAO_BANK, "synthetic", "합성"), now = now,
        ))
        val shared = makeFunding()
        val separate = (0 until GUESTS).map { makeFunding() }
        val detail = makeFunding()
        val hash = BCryptPasswordEncoder().encode("1234")
        contributions.saveAllAndFlush((0 until GUESTS).map { index ->
            Contribution(shared.id, null, "guest$index", 10_000L, ContributionStatus.AWAITING_TRANSFER, hash)
        } + separate.mapIndexed { index, funding ->
            Contribution(funding.id, null, "guest$index", 10_000L, ContributionStatus.AWAITING_TRANSFER, hash)
        } + (0 until 20).map { index ->
            Contribution(detail.id, null, "reader$index", 10_000L, ContributionStatus.AWAITING_TRANSFER, hash)
        })
        fun guests(mode: String): String = (0 until GUESTS).joinToString(prefix = "[", postfix = "]") { index ->
            val key = if (mode == "concentrated") shared.shareKey else separate[index].shareKey
            """{"key":"$key","name":"guest$index"}"""
        }
        val observedPeak = System.getenv("GUEST_HTTP_OBSERVED_PEAK") == "true"
        val cases = if (observedPeak) listOf("concentrated" to 1)
        else listOf("concentrated" to 5, "distributed" to 5, "distributed" to 40, "concentrated" to 40)
        val ordered = if (System.getenv("GUEST_HTTP_REVERSE") == "true") cases.reversed() else cases
        ordered.forEach { (mode, rate) ->
            val id = if (observedPeak) "$mode-auth1pm-read3pm" else "$mode-auth${rate}-read10"
            val summary = outputDir.resolve("$id-summary.json")
            val samples = outputDir.resolve("$id-samples.json")
            val log = outputDir.resolve("$id-k6.log")
            val pool = dataSource.unwrap(HikariDataSource::class.java).hikariPoolMXBean
            val peakActive = AtomicInteger()
            val peakPending = AtomicInteger()
            val sampler = Executors.newSingleThreadScheduledExecutor()
            val cpuBean = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
            val beforeCpu = cpuBean.processCpuTime
            val begin = System.nanoTime()
            val exit = try {
                sampler.scheduleAtFixedRate({
                    peakActive.accumulateAndGet(pool.activeConnections, ::maxOf)
                    peakPending.accumulateAndGet(pool.threadsAwaitingConnection, ::maxOf)
                }, 0, 20, TimeUnit.MILLISECONDS)
                val process = ProcessBuilder("k6", "run", "--quiet", "--summary-export", summary.toString(), "--out", "json=$samples", script.toString())
                    .redirectErrorStream(true).redirectOutput(log.toFile())
                process.environment().putAll(mapOf(
                    "BASE_URL" to "http://127.0.0.1:$port", "GUESTS" to guests(mode), "READ_SHARE_KEY" to detail.shareKey,
                    "AUTH_RPS" to rate.toString(), "READ_RPS" to if (observedPeak) "3" else "10",
                    "AUTH_TIME_UNIT" to if (observedPeak) "1m" else "1s",
                    "READ_TIME_UNIT" to if (observedPeak) "1m" else "1s",
                    "WARMUP_SECONDS" to "5", "MEASURE_SECONDS" to if (observedPeak) "65" else "15",
                ))
                val child = process.start()
                if (!child.waitFor(90, TimeUnit.SECONDS)) {
                    child.destroyForcibly()
                    error("k6 시간 초과: $id")
                }
                child.exitValue()
            } finally {
                sampler.shutdownNow()
                sampler.awaitTermination(5, TimeUnit.SECONDS)
            }
            val wallMs = (System.nanoTime() - begin) / 1_000_000.0
            val cpuMs = (cpuBean.processCpuTime - beforeCpu) / 1_000_000.0
            val meta = "id=$id bcryptLimit=${limit ?: 0} exit=$exit wallMs=$wallMs jvmCpuMs=$cpuMs poolMaxActive=${peakActive.get()} poolMaxPending=${peakPending.get()}\n"
            Files.writeString(outputDir.resolve("$id-metadata.txt"), meta)
            println("GUEST_HTTP_RUN $meta")
            assertEquals(0, exit, "k6 오류: ${Files.readString(log).takeLast(4000)}")
            assertTrue(Files.size(summary) > 0 && Files.size(samples) > 0)
        }
    }

    // 상한 실험은 테스트에서만 수행한다. 프로덕션 BCrypt 동작은 바꾸지 않는다.
    private class LimitedEncoder(limit: Int) : BCryptPasswordEncoder() {
        private val permits = Semaphore(limit, true)
        override fun matchesNonNull(rawPassword: String, encodedPassword: String): Boolean {
            permits.acquire()
            return try { super.matchesNonNull(rawPassword, encodedPassword) } finally { permits.release() }
        }
    }

    companion object {
        private const val GUESTS = 16
        @Container @ServiceConnection @JvmStatic val mysql: MySQLContainer = MySQLContainer("mysql:8.4")
        @Container @JvmStatic val redis: GenericContainer<*> = GenericContainer("redis:7.4-alpine").withExposedPorts(6379)
        @DynamicPropertySource @JvmStatic fun redisProperties(registry: DynamicPropertyRegistry) {
            // 전체 애플리케이션의 primaryDataSource는 직접 바인딩하므로 테스트 프로파일의 H2 설정을 덮는다.
            registry.add("spring.datasource.url") { mysql.jdbcUrl }
            registry.add("spring.datasource.username") { mysql.username }
            registry.add("spring.datasource.password") { mysql.password }
            registry.add("spring.datasource.driver-class-name") { "com.mysql.cj.jdbc.Driver" }
            registry.add("spring.data.redis.host") { redis.host }
            registry.add("spring.data.redis.port") { redis.getMappedPort(6379) }
        }
    }
}

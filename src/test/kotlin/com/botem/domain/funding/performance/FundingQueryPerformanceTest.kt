package com.botem.domain.funding.performance

import com.botem.domain.account.entity.Bank
import com.botem.domain.funding.entity.Funding
import com.botem.domain.funding.entity.FundingPayoutAccountSnapshot
import com.botem.domain.funding.entity.FundingProductSnapshot
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.user.entity.User
import com.botem.domain.user.repository.UserRepository
import com.botem.global.config.JpaAuditingConfig
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.mysql.MySQLContainer
import java.time.LocalDateTime
import kotlin.math.ceil
import kotlin.math.roundToLong
import kotlin.system.measureNanoTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// 동일한 MySQL·데이터셋에서 인덱스 적용 전후를 비교하기 위한 수동 성능 측정이다.
// 대상 펀딩만 있는 테이블은 MySQL이 전체 스캔을 더 싸다고 판단하므로, 다른 펀딩의 보탬도 함께 적재한다.
// 실행: ./gradlew performanceTest --tests 'com.botem.domain.funding.performance.FundingQueryPerformanceTest'
@Tag("performance")
@DataJpaTest
@Import(JpaAuditingConfig::class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(
    properties = [
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.datasource.driver-class-name=",
    ],
)
class FundingQueryPerformanceTest {

    @Autowired
    private lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    private lateinit var userRepository: UserRepository

    @Autowired
    private lateinit var fundingRepository: FundingRepository

    @Test
    fun `펀딩별 활성 보탬 목록 조회는 데이터 규모와 관계없이 Filesort 없이 정렬한다`() {
        val owner = userRepository.saveAndFlush(User(kakaoId = 1L, nickname = "지유", profileImageUrl = null))
        val backgroundFunding = fundingRepository.saveAndFlush(funding(owner.id))
        insertContributions(backgroundFunding.id, BACKGROUND_CONTRIBUTION_COUNT)

        CONTRIBUTION_COUNTS.forEach { contributionCount ->
            val funding = fundingRepository.saveAndFlush(funding(owner.id))
            insertContributions(funding.id, contributionCount)

            val baselinePlan = explain(BASELINE_CONTRIBUTION_LIST_QUERY, funding.id)
            val optimizedPlan = explain(CONTRIBUTION_LIST_QUERY, funding.id)
            val projectionPlan = explain(ACTIVE_CONTRIBUTION_READ_QUERY, funding.id)
            val measurements = measureContributionLists(funding.id, contributionCount)
            val baselineFilesort = hasFilesort(baselinePlan)
            val optimizedFilesort = hasFilesort(optimizedPlan)
            val projectionFilesort = hasFilesort(projectionPlan)

            println(
                """
                PERFORMANCE_RESULT query=contribution-list scenario=before rows=$contributionCount
                backgroundRows=$BACKGROUND_CONTRIBUTION_COUNT
                averageMs=${measurements.baseline.averageMillis} p95Ms=${measurements.baseline.p95Millis}
                rawSamplesMs=${measurements.baseline.rawSamplesMillis}
                filesort=$baselineFilesort
                plan=$baselinePlan
                PERFORMANCE_RESULT query=contribution-list scenario=after rows=$contributionCount
                backgroundRows=$BACKGROUND_CONTRIBUTION_COUNT
                averageMs=${measurements.optimized.averageMillis} p95Ms=${measurements.optimized.p95Millis}
                rawSamplesMs=${measurements.optimized.rawSamplesMillis}
                filesort=$optimizedFilesort
                plan=$optimizedPlan
                PERFORMANCE_RESULT query=contribution-read-projection scenario=after rows=$contributionCount
                backgroundRows=$BACKGROUND_CONTRIBUTION_COUNT
                filesort=$projectionFilesort
                plan=$projectionPlan
                PERFORMANCE_SAMPLE_ORDER rows=$contributionCount
                ${measurements.sampleOrders.joinToString("\n")}
                """.trimIndent(),
            )
            assertTrue(optimizedPlan.contains("contributions"))
            assertTrue(baselineFilesort, "정렬 인덱스를 무시한 기준선에는 Filesort가 발생해야 합니다")
            assertFalse(optimizedFilesort, "펀딩별 보탬 정렬에 Filesort가 발생하면 안 됩니다")
            assertFalse(projectionFilesort, "프로필 조인 Projection도 펀딩별 보탬 정렬에서 Filesort가 발생하면 안 됩니다")
        }
    }

    private fun insertContributions(fundingId: Long, contributionCount: Int) {
        val now = LocalDateTime.of(2026, 12, 1, 12, 0)
        val batchArguments = (0 until contributionCount).map { index ->
            arrayOf(
                fundingId,
                "친구$index",
                now.plusSeconds(index.toLong()),
                now.plusSeconds(index.toLong()),
            )
        }

        jdbcTemplate.batchUpdate(
            """
            INSERT INTO contributions (
                funding_id, participant_name, amount, status, created_at, updated_at
            ) VALUES (?, ?, 10000, 'AWAITING_TRANSFER', ?, ?)
            """.trimIndent(),
            batchArguments,
        )
    }

    private fun explain(query: String, fundingId: Long): String =
        jdbcTemplate.queryForObject("EXPLAIN FORMAT=JSON $query", String::class.java, fundingId).orEmpty()

    private fun measureContributionLists(
        fundingId: Long,
        expectedContributionCount: Int,
    ): ComparisonMeasurements {
        listOf(BASELINE_CONTRIBUTION_LIST_QUERY, CONTRIBUTION_LIST_QUERY).forEach { query ->
            repeat(WARM_UP_COUNT) { queryContributionIds(query, fundingId) }
        }

        val baselineSamples = mutableListOf<Double>()
        val optimizedSamples = mutableListOf<Double>()
        val sampleOrders = buildList {
            repeat(MEASUREMENT_COUNT) { sampleIndex ->
                val order = if (sampleIndex % 2 == 0) {
                    listOf("before" to BASELINE_CONTRIBUTION_LIST_QUERY, "after" to CONTRIBUTION_LIST_QUERY)
                } else {
                    listOf("after" to CONTRIBUTION_LIST_QUERY, "before" to BASELINE_CONTRIBUTION_LIST_QUERY)
                }
                val sampleResults = order.map { (scenario, query) ->
                    scenario to measureContributionList(query, fundingId, expectedContributionCount)
                }.toMap()
                baselineSamples += sampleResults.getValue("before")
                optimizedSamples += sampleResults.getValue("after")
                add(
                    "sample=$sampleIndex order=${order.joinToString("->") { it.first }} " +
                        "beforeMs=${sampleResults.getValue("before").roundToLong()} " +
                        "afterMs=${sampleResults.getValue("after").roundToLong()}",
                )
            }
        }

        return ComparisonMeasurements(
            baseline = Measurement.from(baselineSamples),
            optimized = Measurement.from(optimizedSamples),
            sampleOrders = sampleOrders,
        )
    }

    private fun measureContributionList(query: String, fundingId: Long, expectedContributionCount: Int): Double {
        val elapsedNanos = measureNanoTime {
            assertEquals(expectedContributionCount, queryContributionIds(query, fundingId).size)
        }
        return elapsedNanos / NANOS_PER_MILLISECOND.toDouble()
    }

    private fun queryContributionIds(query: String, fundingId: Long): List<Long> =
        jdbcTemplate.query(query, { row, _ -> row.getLong("id") }, fundingId)

    private fun hasFilesort(plan: String): Boolean = USING_FILESORT_TRUE.containsMatchIn(plan)

    private fun funding(ownerId: Long): Funding =
        Funding.createBirthday(
            ownerId = ownerId,
            targetAmount = 100_000L,
            deadline = LocalDateTime.of(2026, 12, 31, 23, 59),
            story = "성능 측정용 펀딩",
            promise = null,
            product = FundingProductSnapshot(null, "무선 헤드폰", "https://image.example.com/p.jpg", 100_000L, "https://shop.example.com/p"),
            payoutAccount = FundingPayoutAccountSnapshot(null, Bank.KAKAO_BANK, "encrypted-account-number", "지유"),
            now = LocalDateTime.of(2026, 12, 1, 12, 0),
        )

    private data class Measurement(
        val averageMillis: Long,
        val p95Millis: Long,
        val rawSamplesMillis: List<Long>,
    ) {
        companion object {
            fun from(samples: List<Double>): Measurement {
                val sortedSamples = samples.sorted()
                return Measurement(
                    averageMillis = samples.average().roundToLong(),
                    p95Millis = sortedSamples[ceil(sortedSamples.size * 0.95).toInt() - 1].roundToLong(),
                    rawSamplesMillis = samples.map(Double::roundToLong),
                )
            }
        }
    }

    private data class ComparisonMeasurements(
        val baseline: Measurement,
        val optimized: Measurement,
        val sampleOrders: List<String>,
    )

    companion object {
        private val CONTRIBUTION_COUNTS = listOf(100, 1_000, 10_000)
        private const val BACKGROUND_CONTRIBUTION_COUNT = 100_000
        private const val WARM_UP_COUNT = 3
        private const val MEASUREMENT_COUNT = 10
        private const val NANOS_PER_MILLISECOND = 1_000_000L
        private val USING_FILESORT_TRUE = Regex("\"using_filesort\"\\s*:\\s*true")
        private const val CONTRIBUTION_LIST_QUERY = """
            SELECT id
            FROM contributions
            WHERE funding_id = ?
              AND status <> 'CANCELLED'
            ORDER BY created_at ASC, id ASC
        """
        private const val BASELINE_CONTRIBUTION_LIST_QUERY = """
            SELECT id
            FROM contributions IGNORE INDEX (idx_contributions_funding_created_id)
            WHERE funding_id = ?
              AND status <> 'CANCELLED'
            ORDER BY created_at ASC, id ASC
        """
        private const val ACTIVE_CONTRIBUTION_READ_QUERY = """
            SELECT
                contribution.id,
                contribution.participant_user_id,
                contribution.participant_name,
                contribution.amount,
                contribution.status,
                contribution.created_at
            FROM contributions contribution
            WHERE contribution.funding_id = ?
              AND contribution.status <> 'CANCELLED'
            ORDER BY contribution.created_at ASC, contribution.id ASC
        """

        @Container
        @ServiceConnection
        @JvmStatic
        val mysql: MySQLContainer = MySQLContainer("mysql:8.4")
    }
}

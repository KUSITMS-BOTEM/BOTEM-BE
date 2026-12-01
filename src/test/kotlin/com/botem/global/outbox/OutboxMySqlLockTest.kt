package com.botem.global.outbox

import com.botem.global.config.JpaAuditingConfig
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.mysql.MySQLContainer
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 서버 두 대(Blue/Green 겹침 포함)가 동시에 발행해도 같은 행을 가져가지 않는지 실제 MySQL로 확인한다.
// Docker가 필요해 migrationTest로 실행한다
@Tag("migration")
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
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class OutboxMySqlLockTest {

    @Autowired
    private lateinit var outboxEventRepository: OutboxEventRepository

    @Autowired
    private lateinit var transactionTemplate: TransactionTemplate

    @AfterEach
    fun cleanUp() {
        outboxEventRepository.deleteAll()
    }

    @Test
    fun `먼저 잠근 행은 다른 트랜잭션이 기다리지 않고 건너뛴다`() {
        repeat(5) {
            outboxEventRepository.save(OutboxEvent(UUID.randomUUID().toString(), OutboxEventType.USER_WITHDRAWN, it.toLong(), NOW))
        }
        val firstLocked = CountDownLatch(1)
        val secondDone = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()

        val first = executor.submit<List<Long>> {
            transactionTemplate.execute {
                val locked = outboxEventRepository.lockDueEvents(NOW, NOW.minusHours(1), 3).map { it.id }
                firstLocked.countDown()
                // 두 번째 트랜잭션이 끝날 때까지 잠금을 쥐고 있는다
                secondDone.await(10, TimeUnit.SECONDS)
                locked
            }
        }
        firstLocked.await(10, TimeUnit.SECONDS)
        val second = transactionTemplate.execute {
            outboxEventRepository.lockDueEvents(NOW, NOW.minusHours(1), 5).map { it.id }
        }!!
        secondDone.countDown()
        val firstIds = first.get(10, TimeUnit.SECONDS)
        executor.shutdown()

        assertEquals(3, firstIds.size)
        assertEquals(2, second.size)
        assertTrue(firstIds.intersect(second.toSet()).isEmpty())
    }

    companion object {
        private val NOW = LocalDateTime.of(2026, 12, 2, 12, 0)

        @Container
        @ServiceConnection
        @JvmStatic
        val mysql: MySQLContainer = MySQLContainer("mysql:8.4")
    }
}

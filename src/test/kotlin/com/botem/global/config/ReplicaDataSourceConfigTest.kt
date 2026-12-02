package com.botem.global.config

import com.botem.global.property.ReplicaDataSourceProperties
import java.time.Duration
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.AbstractDataSource
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import java.sql.Connection
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReplicaDataSourceConfigTest {

    private val config = ReplicaDataSourceConfig()

    @Test
    fun `replica가 비활성화되면 기존 primary DataSource를 그대로 사용한다`() {
        val primary = countingDataSource("primary-disabled")

        assertSame(primary, config.primaryOnlyDataSource(primary))
    }

    @Test
    fun `readOnly 트랜잭션은 replica를 사용하고 쓰기 트랜잭션은 primary를 사용한다`() {
        val primary = countingDataSource("primary")
        val replica = countingDataSource("replica")
        val dataSource = config.routingDataSource(primary, replica)

        query(dataSource, readOnly = false)
        val primaryConnectionsAfterWrite = primary.connectionCount
        assertTrue(primaryConnectionsAfterWrite > 0)
        assertEquals(0, replica.connectionCount)

        query(dataSource, readOnly = true)

        assertEquals(primaryConnectionsAfterWrite, primary.connectionCount)
        assertTrue(replica.connectionCount > 0)
    }

    @Test
    fun `트랜잭션이 없는 조회는 primary를 사용한다`() {
        val primary = countingDataSource("primary-no-transaction")
        val replica = countingDataSource("replica-no-transaction")
        val dataSource = config.routingDataSource(primary, replica)

        assertEquals(1, JdbcTemplate(dataSource).queryForObject("select 1", Int::class.java))

        assertTrue(primary.connectionCount > 0)
        assertEquals(0, replica.connectionCount)
    }

    @Test
    fun `활성화된 replica의 접속 정보가 없으면 시작 단계에서 거부한다`() {
        assertFailsWith<IllegalArgumentException> {
            config.replicaDataSource(ReplicaDataSourceProperties(enabled = true))
        }
    }

    @Test
    fun `replica 풀은 primary와 같은 autoCommit false 전제를 사용한다`() {
        val replica = config.replicaDataSource(
            ReplicaDataSourceProperties(
                enabled = true,
                url = "jdbc:h2:mem:replica-pool",
                username = "sa",
                password = "",
                hikari = ReplicaDataSourceProperties.Hikari(
                    connectionTimeout = Duration.ofSeconds(1),
                    maxLifetime = Duration.ofMinutes(1),
                ),
            ),
        )

        try {
            assertEquals(false, replica.isAutoCommit)
        } finally {
            replica.close()
        }
    }

    private fun query(dataSource: DataSource, readOnly: Boolean) {
        TransactionTemplate(DataSourceTransactionManager(dataSource)).apply {
            isReadOnly = readOnly
        }.executeWithoutResult {
            assertEquals(1, JdbcTemplate(dataSource).queryForObject("select 1", Int::class.java))
        }
    }

    private fun countingDataSource(name: String): CountingDataSource =
        CountingDataSource(
            DriverManagerDataSource().apply {
                setDriverClassName("org.h2.Driver")
                url = "jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1"
                username = "sa"
            },
        )

    private class CountingDataSource(
        private val delegate: DataSource,
    ) : AbstractDataSource() {

        var connectionCount = 0
            private set

        override fun getConnection(): Connection {
            connectionCount++
            return delegate.connection
        }

        override fun getConnection(username: String, password: String): Connection {
            connectionCount++
            return delegate.getConnection(username, password)
        }
    }
}

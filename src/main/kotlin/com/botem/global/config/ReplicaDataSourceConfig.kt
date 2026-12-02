package com.botem.global.config

import com.botem.global.property.ReplicaDataSourceProperties
import com.zaxxer.hikari.HikariDataSource
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy
import javax.sql.DataSource

@Configuration(proxyBeanMethods = false)
class ReplicaDataSourceConfig {

    @Bean(name = ["primaryDataSource"])
    @ConfigurationProperties("spring.datasource.hikari")
    fun primaryDataSource(properties: DataSourceProperties): HikariDataSource =
        properties.initializeDataSourceBuilder().type(HikariDataSource::class.java).build()

    @Bean(name = ["replicaDataSource"])
    @ConditionalOnProperty(prefix = "datasource.replica", name = ["enabled"], havingValue = "true")
    fun replicaDataSource(properties: ReplicaDataSourceProperties): HikariDataSource {
        val url = requireNotNull(properties.url?.takeIf(String::isNotBlank)) {
            "datasource.replica.enabled=true이면 datasource.replica.url이 필요합니다."
        }
        val username = requireNotNull(properties.username?.takeIf(String::isNotBlank)) {
            "datasource.replica.enabled=true이면 datasource.replica.username이 필요합니다."
        }
        val password = requireNotNull(properties.password) {
            "datasource.replica.enabled=true이면 datasource.replica.password가 필요합니다."
        }

        return HikariDataSource().apply {
            jdbcUrl = url
            this.username = username
            this.password = password
            poolName = "botem-replica"
            isAutoCommit = false
            maximumPoolSize = properties.hikari.maximumPoolSize
            minimumIdle = properties.hikari.minimumIdle
            connectionTimeout = properties.hikari.connectionTimeout.toMillis()
            maxLifetime = properties.hikari.maxLifetime.toMillis()
        }
    }

    @Bean(name = ["dataSource"])
    @Primary
    @ConditionalOnProperty(prefix = "datasource.replica", name = ["enabled"], havingValue = "false", matchIfMissing = true)
    fun primaryOnlyDataSource(@Qualifier("primaryDataSource") primaryDataSource: DataSource): DataSource = primaryDataSource

    @Bean(name = ["dataSource"])
    @Primary
    @ConditionalOnProperty(prefix = "datasource.replica", name = ["enabled"], havingValue = "true")
    fun routingDataSource(
        @Qualifier("primaryDataSource") primaryDataSource: DataSource,
        @Qualifier("replicaDataSource") replicaDataSource: DataSource,
    ): DataSource =
        LazyConnectionDataSourceProxy(
            ReplicaRoutingDataSource().apply {
                setTargetDataSources(
                    mapOf(
                        DataSourceRole.PRIMARY to primaryDataSource,
                        DataSourceRole.REPLICA to replicaDataSource,
                    ),
                )
                setDefaultTargetDataSource(primaryDataSource)
                afterPropertiesSet()
            },
        )
}

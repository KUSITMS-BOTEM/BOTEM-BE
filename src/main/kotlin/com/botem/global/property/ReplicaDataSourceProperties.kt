package com.botem.global.property

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties("datasource.replica")
data class ReplicaDataSourceProperties(
    val enabled: Boolean = false,
    val url: String? = null,
    val username: String? = null,
    val password: String? = null,
    val hikari: Hikari = Hikari(),
) {

    data class Hikari(
        val maximumPoolSize: Int = 5,
        val minimumIdle: Int = 0,
        val connectionTimeout: Duration = Duration.ofSeconds(2),
        val maxLifetime: Duration = Duration.ofMinutes(5),
    )
}

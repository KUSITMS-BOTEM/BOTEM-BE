package com.botem.global.config

import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource
import org.springframework.transaction.support.TransactionSynchronizationManager

enum class DataSourceRole {
    PRIMARY,
    REPLICA,
}

class ReplicaRoutingDataSource : AbstractRoutingDataSource() {

    override fun determineCurrentLookupKey(): DataSourceRole =
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) DataSourceRole.REPLICA else DataSourceRole.PRIMARY
}

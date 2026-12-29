package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "proxy_health_logs")
data class ProxyHealthLogEntity(
    @PrimaryKey val id: String,
    val proxyId: String,
    val endpoint: String,
    val status: String,
    val latencyMs: Long?,
    val errorDetail: String?,
    val checkedAtLabel: String,
    val checkedAtMs: Long
)

package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "proxies",
    indices = [Index(value = ["protocol", "host", "port"], unique = true)]
)
data class ProxyEntity(
    @PrimaryKey val id: String,
    val label: String,
    val protocol: String,
    val host: String,
    val port: Int,
    val country: String = "UNKNOWN",
    val anonymity: String = "",
    val hasAuth: Boolean,
    val source: String,
    val status: String,
    val latencyMs: Long?,
    val avgLatencyMs: Long? = null,
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val lastCheckedAt: String?,
    val errorDetail: String?,
    val createdAtMs: Long,
    val lastUsedAtMs: Long?
)

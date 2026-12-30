package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "vpn_profiles")
data class VpnProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val providerType: String,
    val providerName: String,
    val protocol: String,
    val preferredCountryCode: String?,
    val preferredTier: String,
    val selectedServerId: String?,
    val autoSelectBestServer: Boolean,
    val apiBaseUrl: String,
    val endpointHost: String,
    val endpointPort: Int,
    val tunnelAddressCidr: String,
    val dnsServers: String,
    val mtu: Int,
    val encryptedCredentialsBlob: String,
    val updatedAtMs: Long
)

@Entity(tableName = "vpn_servers")
data class VpnServerEntity(
    @PrimaryKey val id: String,
    val hostname: String,
    val provider: String,
    val countryCode: String,
    val countryName: String,
    val city: String,
    val region: String,
    val ipv4: String,
    val port: Int,
    val protocol: String,
    val tier: String,
    val isAvailable: Boolean,
    val latencyMs: Long?,
    val reliabilityScore: Double,
    val publicKey: String,
    val lastCheckedAtMs: Long?
)

@Entity(tableName = "vpn_history_events")
data class VpnHistoryEventEntity(
    @PrimaryKey val id: String,
    val eventType: String,
    val status: String,
    val serverName: String,
    val countryCode: String,
    val publicIp: String,
    val details: String,
    val timestampMs: Long
)

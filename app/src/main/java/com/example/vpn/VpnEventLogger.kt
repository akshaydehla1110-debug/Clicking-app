package com.example.vpn

import com.example.data.local.VpnDao
import com.example.data.local.VpnHistoryEventEntity
import com.example.model.LogSeverity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Persists VPN connection/disconnection/drop/reconnection/verification events
 * to Room SQLite and forwards sanitized entries to the TabPulse QA activity log.
 * Never logs authentication tokens, passwords, or private keys.
 */
class VpnEventLogger(
    private val vpnDao: VpnDao,
    private val scope: CoroutineScope,
    private val onAppLog: (LogSeverity, String, String) -> Unit
) {
    val historyFlow: Flow<List<VpnHistoryEvent>> = vpnDao.observeHistory().map { rows ->
        rows.map { row ->
            VpnHistoryEvent(
                id = row.id,
                eventType = row.eventType,
                status = row.status,
                serverName = row.serverName,
                countryCode = row.countryCode,
                publicIp = row.publicIp,
                details = row.details,
                timestampMs = row.timestampMs
            )
        }
    }

    fun logEvent(
        eventType: String,
        status: String,
        serverName: String = "",
        countryCode: String = "",
        publicIp: String = "",
        details: String,
        severity: LogSeverity = LogSeverity.INFO
    ) {
        val safeDetails = VpnCredentialCrypto.redactSecrets(details).take(240)
        val safeServer = VpnCredentialCrypto.redactSecrets(serverName).take(100)
        val entity = VpnHistoryEventEntity(
            id = UUID.randomUUID().toString(),
            eventType = eventType,
            status = status,
            serverName = safeServer,
            countryCode = countryCode.uppercase().take(8),
            publicIp = publicIp.take(64),
            details = safeDetails,
            timestampMs = System.currentTimeMillis()
        )
        scope.launch(Dispatchers.IO) {
            runCatching { vpnDao.insertHistoryEvent(entity) }
        }
        onAppLog(severity, "VPN_$eventType", "$safeServer [$countryCode] · $safeDetails")
    }

    suspend fun clearHistory() {
        vpnDao.clearHistory()
    }
}

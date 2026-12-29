package com.example.data.local

import com.example.data.SecurityGuards
import com.example.model.ProxyEntry
import com.example.model.ProxyHealthLogUi
import com.example.model.ProxyProtocol
import com.example.model.ProxyStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

class ProxyRepository(private val dao: ProxyDao) {

    val allProxies: Flow<List<ProxyEntry>> = dao.observeAll().map { entities ->
        entities.map { it.toDomain() }
    }

    val healthLogs: Flow<List<ProxyHealthLogUi>> = dao.observeHealthLogs().map { rows ->
        rows.map {
            ProxyHealthLogUi(
                id = it.id,
                proxyId = it.proxyId,
                endpoint = it.endpoint,
                status = ProxyStatus.entries.firstOrNull { s -> s.name == it.status } ?: ProxyStatus.UNTESTED,
                latencyMs = it.latencyMs,
                errorDetail = it.errorDetail,
                checkedAtLabel = it.checkedAtLabel,
                checkedAtMs = it.checkedAtMs
            )
        }
    }

    suspend fun insertProxy(entry: ProxyEntry): Boolean {
        return dao.insertIgnore(entry.toEntity()) != -1L
    }

    suspend fun insertAll(entries: List<ProxyEntry>): Int {
        if (entries.isEmpty()) return 0
        val results = dao.insertAllIgnore(entries.map { it.toEntity() })
        return results.count { it != -1L }
    }

    suspend fun updateCheckResult(entry: ProxyEntry, recordHealthLog: Boolean = true) {
        val existing = dao.getById(entry.id)
        var succ = existing?.successCount ?: entry.successCount
        var fail = existing?.failureCount ?: entry.failureCount
        var avg = existing?.avgLatencyMs ?: entry.avgLatencyMs

        if (entry.status == ProxyStatus.WORKING) {
            succ += 1
            val ms = entry.latencyMs
            if (ms != null) {
                avg = if (avg == null || succ <= 1) ms else ((avg * (succ - 1)) + ms) / succ
            }
        } else if (entry.status == ProxyStatus.FAILED) {
            fail += 1
        }

        val safeError = entry.errorDetail?.let { SecurityGuards.maskProxyCredentials(it) }
        dao.updateCheckStats(
            id = entry.id,
            status = entry.status.name,
            latencyMs = entry.latencyMs,
            avgLatencyMs = avg,
            successCount = succ,
            failureCount = fail,
            lastCheckedAt = entry.lastCheckedAt,
            errorDetail = safeError
        )

        if (recordHealthLog && (entry.status == ProxyStatus.WORKING || entry.status == ProxyStatus.FAILED)) {
            dao.insertHealthLog(
                ProxyHealthLogEntity(
                    id = UUID.randomUUID().toString(),
                    proxyId = entry.id,
                    endpoint = entry.displayEndpoint,
                    status = entry.status.name,
                    latencyMs = entry.latencyMs,
                    errorDetail = safeError,
                    checkedAtLabel = entry.lastCheckedAt.orEmpty(),
                    checkedAtMs = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun markAllChecking() {
        dao.markAllStatus(ProxyStatus.CHECKING.name)
    }

    suspend fun clearHealthLogs() {
        dao.clearHealthLogs()
    }

    suspend fun markUsed(proxyId: String) {
        dao.markUsed(proxyId, System.currentTimeMillis())
    }

    suspend fun deleteById(proxyId: String) {
        dao.deleteLogsForProxy(proxyId)
        dao.deleteById(proxyId)
    }

    suspend fun deleteAll() {
        dao.clearHealthLogs()
        dao.deleteAll()
    }

    private fun ProxyEntity.toDomain(): ProxyEntry {
        val proto = ProxyProtocol.entries.firstOrNull { it.scheme.equals(protocol, ignoreCase = true) }
            ?: ProxyProtocol.HTTP
        val st = ProxyStatus.entries.firstOrNull { it.name.equals(status, ignoreCase = true) }
            ?: ProxyStatus.UNTESTED
        return ProxyEntry(
            id = id,
            host = host,
            port = port,
            protocol = proto,
            country = country.ifBlank { "UNKNOWN" },
            anonymity = anonymity,
            label = label,
            hasAuth = hasAuth,
            source = source,
            status = st,
            latencyMs = latencyMs,
            avgLatencyMs = avgLatencyMs,
            successCount = successCount,
            failureCount = failureCount,
            lastCheckedAt = lastCheckedAt,
            errorDetail = errorDetail,
            createdAtMs = createdAtMs,
            lastUsedAtMs = lastUsedAtMs
        )
    }

    private fun ProxyEntry.toEntity(): ProxyEntity {
        return ProxyEntity(
            id = id,
            label = label.trim(),
            protocol = protocol.scheme,
            host = host.trim().lowercase(),
            port = port,
            country = country.trim().uppercase().ifBlank { "UNKNOWN" },
            anonymity = anonymity.trim(),
            hasAuth = hasAuth,
            source = source,
            status = status.name,
            latencyMs = latencyMs,
            avgLatencyMs = avgLatencyMs,
            successCount = successCount,
            failureCount = failureCount,
            lastCheckedAt = lastCheckedAt,
            errorDetail = errorDetail,
            createdAtMs = createdAtMs,
            lastUsedAtMs = lastUsedAtMs
        )
    }
}

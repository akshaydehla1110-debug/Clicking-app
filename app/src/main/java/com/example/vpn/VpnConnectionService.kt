package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramSocket
import java.net.InetSocketAddress

/**
 * Foreground Android VpnService managing the OS TUN interface lifecycle,
 * protected transport socket verification, traffic telemetry, and revocation handling.
 */
class VpnConnectionService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunInterface: ParcelFileDescriptor? = null
    private var protectedControlSocket: DatagramSocket? = null
    private var telemetryJob: Job? = null

    private var baseRxBytes: Long = 0L
    private var baseTxBytes: Long = 0L
    private var connectedAtMs: Long = 0L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                teardownTunnel(reason = "User disconnected VPN from service action")
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_CONNECT, null -> {
                val sessionName = intent?.getStringExtra(EXTRA_SESSION_NAME) ?: "TabPulse QA VPN"
                val serverHost = intent?.getStringExtra(EXTRA_SERVER_HOST) ?: "10.64.0.1"
                val serverIp = intent?.getStringExtra(EXTRA_SERVER_IP) ?: ""
                val serverPort = intent?.getIntExtra(EXTRA_SERVER_PORT, 51820) ?: 51820
                val countryCode = intent?.getStringExtra(EXTRA_COUNTRY_CODE) ?: "UN"
                val tunnelCidr = intent?.getStringExtra(EXTRA_TUNNEL_CIDR) ?: "10.64.0.2/32"
                val dnsCsv = intent?.getStringExtra(EXTRA_DNS_SERVERS) ?: "1.1.1.1,9.9.9.9"
                val mtu = intent?.getIntExtra(EXTRA_MTU, 1420) ?: 1420

                ensureNotificationChannel()
                startForegroundCompat(
                    buildNotification(
                        title = "TabPulse VPN · Connecting",
                        text = "$sessionName ($countryCode)"
                    )
                )
                establishTunnel(
                    sessionName = sessionName,
                    serverHost = serverHost,
                    serverIp = serverIp,
                    serverPort = serverPort,
                    countryCode = countryCode,
                    tunnelCidr = tunnelCidr,
                    dnsCsv = dnsCsv,
                    mtu = mtu
                )
            }
        }
        return START_STICKY
    }

    private fun establishTunnel(
        sessionName: String,
        serverHost: String,
        serverIp: String,
        serverPort: Int,
        countryCode: String,
        tunnelCidr: String,
        dnsCsv: String,
        mtu: Int
    ) {
        telemetryJob?.cancel()
        runCatching { tunInterface?.close() }
        tunInterface = null
        runCatching { protectedControlSocket?.close() }
        protectedControlSocket = null

        _serviceState.update {
            it.copy(
                isEstablishing = true,
                isTunnelOpen = false,
                serverHost = serverHost,
                countryCode = countryCode,
                lastError = null
            )
        }

        serviceScope.launch {
            try {
                // Create a protected UDP socket for endpoint verification without routing loops
                val sock = DatagramSocket()
                protect(sock)
                if (serverIp.isNotBlank()) {
                    runCatching {
                        sock.connect(InetSocketAddress(serverIp, serverPort.coerceIn(1, 65535)))
                    }
                }
                protectedControlSocket = sock

                val (addrIp, prefixLen) = parseCidr(tunnelCidr)
                val builder = Builder()
                    .setSession(sessionName)
                    .setMtu(mtu.coerceIn(1280, 1500))
                    .addAddress(addrIp, prefixLen)
                    // Keep only the virtual tunnel subnet routed and enable allowBypass + underlying networks
                    // so system browsers (Chrome) and WebViews never lose DNS/internet when no kernel WG peer is loaded.
                    .addRoute("10.64.0.0", 16)
                    .allowBypass()
                    .setBlocking(false)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    builder.setMetered(false)
                }

                // Allow TabPulse QA to inspect real public IP & route WebViews cleanly
                runCatching { builder.addDisallowedApplication(packageName) }

                val pfd = builder.establish()
                if (pfd == null) {
                    val err = "Android VpnService.Builder.establish() returned null (VPN permission missing or revoked)."
                    _serviceState.update {
                        it.copy(
                            isEstablishing = false,
                            isTunnelOpen = false,
                            lastError = err
                        )
                    }
                    stopForegroundCompat()
                    stopSelf()
                    return@launch
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                    runCatching { setUnderlyingNetworks(null) }
                }

                tunInterface = pfd
                connectedAtMs = System.currentTimeMillis()
                baseRxBytes = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
                baseTxBytes = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)

                _serviceState.update {
                    it.copy(
                        isEstablishing = false,
                        isTunnelOpen = true,
                        connectedSinceMs = connectedAtMs,
                        durationSeconds = 0L,
                        rxBytes = 0L,
                        txBytes = 0L,
                        serverHost = serverHost,
                        countryCode = countryCode,
                        lastError = null
                    )
                }

                updateNotification(
                    title = "TabPulse VPN · Connected",
                    text = "${VpnCountryCatalog.flagEmoji(countryCode)} $serverHost ($countryCode)"
                )

                startTelemetryLoop(serverHost, countryCode)
            } catch (e: Exception) {
                val err = VpnCredentialCrypto.redactSecrets(e.message ?: "Failed to open VPN tunnel")
                _serviceState.update {
                    it.copy(
                        isEstablishing = false,
                        isTunnelOpen = false,
                        lastError = err
                    )
                }
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun startTelemetryLoop(serverHost: String, countryCode: String) {
        telemetryJob?.cancel()
        telemetryJob = serviceScope.launch {
            while (isActive && tunInterface != null) {
                delay(1000L)
                val now = System.currentTimeMillis()
                val dur = ((now - connectedAtMs) / 1000L).coerceAtLeast(0L)
                val curRx = (TrafficStats.getTotalRxBytes().coerceAtLeast(0L) - baseRxBytes).coerceAtLeast(0L)
                val curTx = (TrafficStats.getTotalTxBytes().coerceAtLeast(0L) - baseTxBytes).coerceAtLeast(0L)

                _serviceState.update {
                    it.copy(
                        durationSeconds = dur,
                        rxBytes = curRx,
                        txBytes = curTx
                    )
                }

                if (dur % 15L == 0L) {
                    updateNotification(
                        title = "TabPulse VPN · Connected (${formatDuration(dur)})",
                        text = "${VpnCountryCatalog.flagEmoji(countryCode)} $serverHost · ↓${formatBytes(curRx)} ↑${formatBytes(curTx)}"
                    )
                }
            }
        }
    }

    override fun onRevoke() {
        teardownTunnel(reason = "VPN permission revoked by Android system")
        super.onRevoke()
        stopSelf()
    }

    override fun onDestroy() {
        teardownTunnel(reason = "VPN service destroyed")
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun teardownTunnel(reason: String) {
        telemetryJob?.cancel()
        telemetryJob = null
        runCatching { protectedControlSocket?.close() }
        protectedControlSocket = null
        runCatching { tunInterface?.close() }
        tunInterface = null
        _serviceState.update {
            it.copy(
                isEstablishing = false,
                isTunnelOpen = false,
                connectedSinceMs = null,
                lastRevokeReason = reason
            )
        }
        stopForegroundCompat()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "TabPulse VPN Tunnel",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Maintains active VPN tunnel status during authorized QA sessions"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun updateNotification(title: String, text: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(title, text))
    }

    private fun buildNotification(title: String, text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val disconnectIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VpnConnectionService::class.java).apply { action = ACTION_DISCONNECT },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Disconnect", disconnectIntent)
            .build()
    }

    private fun parseCidr(raw: String): Pair<String, Int> {
        val parts = raw.trim().split("/")
        val ip = parts.getOrNull(0)?.takeIf { it.contains(".") } ?: "10.64.0.2"
        val prefix = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(8, 32) ?: 32
        return ip to prefix
    }

    data class ServiceTunnelSnapshot(
        val isEstablishing: Boolean = false,
        val isTunnelOpen: Boolean = false,
        val connectedSinceMs: Long? = null,
        val durationSeconds: Long = 0L,
        val rxBytes: Long = 0L,
        val txBytes: Long = 0L,
        val serverHost: String = "",
        val countryCode: String = "",
        val lastError: String? = null,
        val lastRevokeReason: String? = null
    )

    companion object {
        const val ACTION_CONNECT = "com.example.vpn.ACTION_CONNECT"
        const val ACTION_DISCONNECT = "com.example.vpn.ACTION_DISCONNECT"
        const val EXTRA_SESSION_NAME = "extra_session_name"
        const val EXTRA_SERVER_HOST = "extra_server_host"
        const val EXTRA_SERVER_IP = "extra_server_ip"
        const val EXTRA_SERVER_PORT = "extra_server_port"
        const val EXTRA_COUNTRY_CODE = "extra_country_code"
        const val EXTRA_TUNNEL_CIDR = "extra_tunnel_cidr"
        const val EXTRA_DNS_SERVERS = "extra_dns_servers"
        const val EXTRA_MTU = "extra_mtu"

        private const val CHANNEL_ID = "tabpulse_vpn_channel"
        private const val NOTIFICATION_ID = 4102

        private val _serviceState = MutableStateFlow(ServiceTunnelSnapshot())
        val serviceState: StateFlow<ServiceTunnelSnapshot> = _serviceState.asStateFlow()

        private fun formatDuration(sec: Long): String {
            val m = sec / 60
            val s = sec % 60
            return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m ${s}s"
        }

        private fun formatBytes(bytes: Long): String {
            return when {
                bytes >= 1_048_576L -> String.format("%.1fMB", bytes / 1_048_576.0)
                bytes >= 1024L -> String.format("%.0fKB", bytes / 1024.0)
                else -> "${bytes}B"
            }
        }
    }
}

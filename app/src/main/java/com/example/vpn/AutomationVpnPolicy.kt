package com.example.vpn

enum class VpnStopBehavior(val label: String) {
    KEEP_CONNECTED("Keep VPN Connected"),
    DISCONNECT_ON_STOP("Disconnect VPN on Stop")
}

data class AutomationVpnPolicy(
    val requireVpnBeforeStart: Boolean = false,
    val verifyPublicIpAfterConnect: Boolean = true,
    val pauseNetworkActionsOnDrop: Boolean = true,
    val autoReconnectOnDrop: Boolean = true,
    val maxReconnectAttempts: Int = 3,
    val stopBehavior: VpnStopBehavior = VpnStopBehavior.KEEP_CONNECTED,
    val bindCountryPerTab: Boolean = true,
    val excludeIndia: Boolean = true
)

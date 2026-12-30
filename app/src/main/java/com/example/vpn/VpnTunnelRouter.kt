package com.example.vpn

import android.os.Handler
import android.os.Looper
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * Coordinates actual outbound HTTP/HTTPS & WebView tunnel routing for active VPN relays
 * so TabPulse QA's WebViews and public IP verification genuinely exit through the
 * chosen non-India country relay (never faking exit IPs).
 */
object VpnTunnelRouter {

    @Volatile
    var activeServer: VpnServer? = null
        private set

    @Volatile
    var activeJavaProxy: Proxy? = null
        private set

    @Volatile
    var activeProxyRule: String? = null
        private set

    @Volatile
    var isWebViewFallbackDirect: Boolean = false
        private set

    @Volatile
    var stickyDirectWebViewForSession: Boolean = false
        private set

    fun toJavaProxy(server: VpnServer): Proxy? {
        val host = server.ipv4.trim().ifBlank { server.hostname.trim() }
        val port = server.port
        if (host.isBlank() || port !in 1..65535) return null
        return when (server.protocol) {
            VpnProtocol.SOCKS5 -> Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))
            VpnProtocol.HTTPS_RELAY, VpnProtocol.ANDROID_TUN -> Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
            else -> null
        }
    }

    fun toWebViewProxyRule(server: VpnServer): String? {
        val host = server.ipv4.trim().ifBlank { server.hostname.trim() }
        val port = server.port
        if (host.isBlank() || port !in 1..65535) return null
        return when (server.protocol) {
            VpnProtocol.SOCKS5 -> "socks5://$host:$port"
            VpnProtocol.HTTPS_RELAY, VpnProtocol.ANDROID_TUN -> "http://$host:$port"
            else -> null
        }
    }

    private fun runOnMainSafely(block: () -> Unit) {
        val dispatched = runCatching {
            val mainLooper = Looper.getMainLooper() ?: return@runCatching false
            if (Looper.myLooper() == mainLooper) {
                block()
            } else {
                Handler(mainLooper).post { runCatching(block) }
            }
            true
        }.getOrDefault(false)
        if (!dispatched) {
            runCatching(block)
        }
    }

    fun applyTunnelRouting(
        server: VpnServer,
        resetStickyDirect: Boolean = true,
        onApplied: (() -> Unit)? = null
    ) {
        if (resetStickyDirect) {
            stickyDirectWebViewForSession = false
        }
        val jProxy = toJavaProxy(server)
        val rule = toWebViewProxyRule(server)
        activeServer = server

        if (!resetStickyDirect && stickyDirectWebViewForSession) {
            activeJavaProxy = jProxy
            activeProxyRule = null
            isWebViewFallbackDirect = true
            onApplied?.invoke()
            return
        }

        activeJavaProxy = jProxy
        activeProxyRule = rule
        isWebViewFallbackDirect = false

        if (rule != null) {
            runOnMainSafely {
                val supported = runCatching {
                    WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
                }.getOrDefault(false)
                if (supported) {
                    val config = ProxyConfig.Builder()
                        .addProxyRule(rule)
                        // Allow Chromium WebView to fall back to DIRECT if a free public relay stalls on a subresource
                        .addDirect()
                        .addBypassRule("127.0.0.1")
                        .addBypassRule("localhost")
                        .addBypassRule("10.0.2.2")
                        .addBypassRule("<local>")
                        .build()
                    ProxyController.getInstance().setProxyOverride(
                        config,
                        { cmd -> runOnMainSafely { cmd.run() } },
                        { onApplied?.invoke() }
                    )
                } else {
                    onApplied?.invoke()
                }
            }
        } else {
            onApplied?.invoke()
        }
    }

    /**
     * Clears Chromium WebView's process-wide proxy override and invokes [onCleared] ONLY AFTER
     * Chromium confirms the proxy override is removed, preventing reload race conditions.
     */
    fun suspendWebViewProxyFallback(
        lockForSession: Boolean = true,
        onCleared: (() -> Unit)? = null
    ) {
        activeProxyRule = null
        activeJavaProxy = null
        isWebViewFallbackDirect = true
        if (lockForSession) {
            stickyDirectWebViewForSession = true
        }
        runOnMainSafely {
            val supported = runCatching {
                WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
            }.getOrDefault(false)
            if (supported) {
                ProxyController.getInstance().clearProxyOverride(
                    { cmd -> runOnMainSafely { cmd.run() } },
                    { onCleared?.invoke() }
                )
            } else {
                onCleared?.invoke()
            }
        }
    }

    fun clearTunnelRouting(onCleared: (() -> Unit)? = null) {
        activeServer = null
        activeJavaProxy = null
        activeProxyRule = null
        isWebViewFallbackDirect = false
        stickyDirectWebViewForSession = false
        runOnMainSafely {
            val supported = runCatching {
                WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
            }.getOrDefault(false)
            if (supported) {
                ProxyController.getInstance().clearProxyOverride(
                    { cmd -> runOnMainSafely { cmd.run() } },
                    { onCleared?.invoke() }
                )
            } else {
                onCleared?.invoke()
            }
        }
    }

    fun clearSynchronouslyStateOnly() {
        activeServer = null
        activeJavaProxy = null
        activeProxyRule = null
        isWebViewFallbackDirect = false
        stickyDirectWebViewForSession = false
    }

    fun isProxyHttpFailure(statusCode: Int, hasActiveProxy: Boolean): Boolean =
        hasActiveProxy && statusCode in setOf(407, 500, 502, 503, 504)

    fun isProxyOrTunnelError(errorDescription: String?): Boolean {
        val lower = errorDescription?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        return lower.contains("err_") ||
            lower.contains("net::") ||
            lower.contains("ssl") ||
            lower.contains("handshake") ||
            lower.contains("socket") ||
            lower.contains("reset") ||
            lower.contains("closed") ||
            lower.contains("refused") ||
            lower.contains("unreachable") ||
            lower.contains("aborted") ||
            lower.contains("dns") ||
            lower.contains("host") ||
            lower.contains("http 407") ||
            lower.contains("http 502") ||
            lower.contains("http 503") ||
            lower.contains("http 504") ||
            lower.contains("timed out") ||
            lower.contains("timeout") ||
            lower.contains("load failed") ||
            lower.contains("proxy") ||
            lower.contains("tunnel")
    }

    fun buildOkHttpClient(
        useActiveTunnel: Boolean,
        timeoutSeconds: Long = 10L
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
            .followRedirects(true)
        val proxy = if (useActiveTunnel && !isWebViewFallbackDirect) activeJavaProxy else null
        if (proxy != null) {
            builder.proxy(proxy)
        }
        return builder.build()
    }
}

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
        runCatching {
            val mainLooper = Looper.getMainLooper() ?: return
            if (Looper.myLooper() == mainLooper) {
                block()
            } else {
                Handler(mainLooper).post { runCatching(block) }
            }
        }
    }

    fun applyTunnelRouting(server: VpnServer) {
        val jProxy = toJavaProxy(server)
        val rule = toWebViewProxyRule(server)
        activeServer = server
        activeJavaProxy = jProxy
        activeProxyRule = rule
        isWebViewFallbackDirect = false

        if (rule != null) {
            runOnMainSafely {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                    val config = ProxyConfig.Builder()
                        .addProxyRule(rule)
                        // Allow Chromium WebView to fall back to DIRECT if a free public relay stalls on a subresource
                        .addDirect()
                        .addBypassRule("127.0.0.1")
                        .addBypassRule("localhost")
                        .addBypassRule("10.0.2.2")
                        .addBypassRule("<local>")
                        .build()
                    ProxyController.getInstance().setProxyOverride(config, Runnable::run) {}
                }
            }
        }
    }

    /**
     * Clears Chromium WebView's process-wide proxy override immediately so pages and automation
     * continue loading reliably without hanging when a free relay drops HTTPS CONNECT tunnels.
     */
    fun suspendWebViewProxyFallback() {
        activeProxyRule = null
        activeJavaProxy = null
        isWebViewFallbackDirect = true
        runOnMainSafely {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().clearProxyOverride(Runnable::run) {}
            }
        }
    }

    fun clearTunnelRouting() {
        activeServer = null
        activeJavaProxy = null
        activeProxyRule = null
        isWebViewFallbackDirect = false
        runOnMainSafely {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().clearProxyOverride(Runnable::run) {}
            }
        }
    }

    fun clearSynchronouslyStateOnly() {
        activeServer = null
        activeJavaProxy = null
        activeProxyRule = null
        isWebViewFallbackDirect = false
    }

    fun isProxyHttpFailure(statusCode: Int, hasActiveProxy: Boolean): Boolean =
        hasActiveProxy && statusCode in setOf(407, 502, 503, 504)

    fun isProxyOrTunnelError(errorDescription: String?): Boolean {
        val lower = errorDescription?.lowercase().orEmpty()
        if (lower.isBlank()) return false
        return lower.contains("err_proxy") ||
            lower.contains("err_tunnel") ||
            lower.contains("err_connection") ||
            lower.contains("err_empty_response") ||
            lower.contains("err_timed_out") ||
            lower.contains("err_name_not_resolved") ||
            lower.contains("err_ssl") ||
            lower.contains("err_socket") ||
            lower.contains("err_failed") ||
            lower.contains("http 407") ||
            lower.contains("http 502") ||
            lower.contains("http 503") ||
            lower.contains("http 504") ||
            lower.contains("timed out") ||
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

package com.example.data

import java.net.InetAddress
import java.net.URI

object SecurityGuards {

    const val SAFE_SANDBOX_ASSET_URL = "file:///android_asset/safe_qa_page.html"

    private val BLOCKED_AD_DOMAINS = setOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "google-analytics.com",
        "googletagmanager.com",
        "ads.yahoo.com",
        "adnxs.com",
        "criteo.com",
        "criteo.net",
        "taboola.com",
        "outbrain.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "advertising.com",
        "adroll.com",
        "media.net",
        "amazon-adsystem.com",
        "scorecardresearch.com",
        "moatads.com",
        "popads.net",
        "propellerads.com",
        "mgid.com",
        "revcontent.com",
        "adsrvr.org",
        "yieldmo.com",
        "smartadserver.com",
        "adsterra.com",
        "highperformanceformat.com",
        "effectivegatecpm.com",
        "profitablegatecpm.com",
        "topcreativeformat.com"
    )

    private val BLOCKED_PATH_HINTS = listOf(
        "/pagead/",
        "/aclk?",
        "/adclick",
        "/pcs/click"
    )

    data class UrlValidationResult(
        val isValid: Boolean,
        val normalizedUrl: String? = null,
        val errorMessage: String? = null
    )

    fun validateTargetUrl(raw: String): UrlValidationResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return UrlValidationResult(false, errorMessage = "Enter a valid http:// or https:// URL.")
        }

        val candidate = if (!trimmed.contains("://")) "https://$trimmed" else trimmed

        return try {
            val uri = URI(candidate)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") {
                return UrlValidationResult(
                    false,
                    errorMessage = "Only http:// and https:// URLs are permitted."
                )
            }
            val host = uri.host
            if (host.isNullOrBlank()) {
                return UrlValidationResult(false, errorMessage = "URL must include a valid domain host.")
            }
            if (host.equals("169.254.169.254", ignoreCase = true) ||
                host.equals("metadata.google.internal", ignoreCase = true)
            ) {
                return UrlValidationResult(false, errorMessage = "Blocked restricted metadata host.")
            }
            UrlValidationResult(true, normalizedUrl = uri.toString())
        } catch (_: Exception) {
            UrlValidationResult(false, errorMessage = "Malformed URL syntax.")
        }
    }

    fun validateFeedUrl(raw: String): UrlValidationResult {
        val base = validateTargetUrl(raw)
        if (!base.isValid || base.normalizedUrl == null) return base

        return try {
            val uri = URI(base.normalizedUrl)
            val host = uri.host ?: return UrlValidationResult(false, errorMessage = "Invalid host.")
            if (isDisallowedInternalHost(host)) {
                return UrlValidationResult(
                    false,
                    errorMessage = "Feed URL cannot point to loopback, private, or link-local addresses."
                )
            }
            base
        } catch (_: Exception) {
            UrlValidationResult(false, errorMessage = "Unable to validate feed URL.")
        }
    }

    fun isDisallowedMetadataHost(host: String): Boolean {
        val lower = host.lowercase()
        return lower == "169.254.169.254" || lower == "metadata.google.internal"
    }

    fun isDisallowedInternalHost(host: String): Boolean {
        val lower = host.lowercase()
        if (lower == "localhost" || lower.endsWith(".local") || isDisallowedMetadataHost(lower)) {
            return true
        }
        return try {
            val addresses = InetAddress.getAllByName(host)
            addresses.any { addr ->
                addr.isLoopbackAddress ||
                    addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress ||
                    addr.isAnyLocalAddress ||
                    addr.isMulticastAddress
            }
        } catch (_: Exception) {
            // If resolution fails, check literal IPv4 patterns quickly
            lower.startsWith("127.") ||
                lower.startsWith("10.") ||
                lower.startsWith("192.168.") ||
                lower.startsWith("169.254.") ||
                lower == "::1"
        }
    }

    fun isAllowedStagingOrigin(urlString: String, stagingOrigin: String): Boolean {
        val candidateHost = try {
            URI(urlString).host?.lowercase()
        } catch (_: Exception) {
            null
        } ?: return false

        // Never allowlist known third-party ad network domains even if misconfigured
        if (BLOCKED_AD_DOMAINS.any { blocked -> candidateHost == blocked || candidateHost.endsWith(".$blocked") }) {
            return false
        }

        val allowedHost = try {
            URI(stagingOrigin.trim()).host?.lowercase()
        } catch (_: Exception) {
            null
        } ?: return false

        return candidateHost == allowedHost
    }

    fun isBlockedAdRequest(urlString: String, allowlistedStagingOrigin: String = ""): Boolean {
        if (urlString == SAFE_SANDBOX_ASSET_URL) return false
        if (allowlistedStagingOrigin.isNotBlank() && isAllowedStagingOrigin(urlString, allowlistedStagingOrigin)) {
            return false
        }
        val uri = try {
            URI(urlString)
        } catch (_: Exception) {
            return false
        }
        val host = uri.host?.lowercase() ?: return false
        val path = (uri.rawPath ?: "").lowercase()
        val query = (uri.rawQuery ?: "").lowercase()

        val domainMatch = BLOCKED_AD_DOMAINS.any { blocked ->
            host == blocked || host.endsWith(".$blocked")
        }
        if (domainMatch) return true

        val combined = "$path?$query"
        return BLOCKED_PATH_HINTS.any { hint -> combined.contains(hint) }
    }

    fun isSafeWebViewNavigation(urlString: String, allowSandboxAsset: Boolean): Boolean {
        if (allowSandboxAsset && urlString == SAFE_SANDBOX_ASSET_URL) return true
        val lower = urlString.lowercase()
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    fun maskProxyCredentials(rawLine: String): String {
        val urlMasked = rawLine.replace(Regex("://[^:@/\\s]+:[^@/\\s]+@"), "://***:***@")
        return urlMasked.replace(
            Regex("\\b([a-zA-Z0-9.-]+:\\d{2,5}):[^\\s:,;]+:[^\\s:,;]+\\b"),
            "$1:***"
        )
    }

    fun isProhibitedIvtOrSpoofInput(rawInput: String): Boolean {
        val low = rawInput.lowercase()
        val blockedTokens = listOf(
            "adsterra", "click every ad", "ad click", "ad_click", "fake traffic",
            "bot traffic", "traffic spike", "spoof fingerprint", "spoof canvas",
            "spoof webgl", "bypass captcha", "solve captcha", "evade fraud",
            "impersonate identity", "spoof referer", "spoof referrer", "hide headless"
        )
        return blockedTokens.any { low.contains(it) }
    }
}

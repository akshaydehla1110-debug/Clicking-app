package com.example.data

import com.example.model.ProxyEntry
import com.example.model.ProxyProtocol
import com.example.model.ProxyStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

object ProxyChecker {

    private const val CONNECT_TIMEOUT_MS = 3500
    private const val MAX_IMPORT_CHARS = 250_000
    private const val PROXYDB_COOLDOWN_MS = 30_000L
    @Volatile private var lastProxyDbFetchAtMs = 0L
    private val PERMITTED_PROXYDB_HOSTS = setOf("proxydb.net", "www.proxydb.net")

    private val feedHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }

    data class ParseResult(
        val entries: List<ProxyEntry>,
        val skippedLines: Int
    )

    data class FeedImportResult(
        val success: Boolean,
        val entries: List<ProxyEntry> = emptyList(),
        val message: String
    )

    fun parseProxyList(
        rawText: String,
        sourceLabel: String = "User List",
        defaultProtocol: ProxyProtocol = ProxyProtocol.HTTP,
        defaultCountry: String = "UNKNOWN"
    ): ParseResult {
        val entries = mutableListOf<ProxyEntry>()
        var skipped = 0
        val seen = mutableSetOf<String>()

        rawText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            .forEach { line ->
                val parsed = parseSingleProxy(line, sourceLabel, defaultProtocol, defaultCountry)
                if (parsed != null) {
                    val key = "${parsed.protocol.scheme}://${parsed.host.lowercase()}:${parsed.port}"
                    if (seen.add(key)) entries.add(parsed)
                } else {
                    skipped++
                }
            }

        return ParseResult(entries, skipped)
    }

    fun parseImportedContent(
        rawText: String,
        sourceLabel: String = "ProxyDB Import",
        defaultProtocol: ProxyProtocol = ProxyProtocol.HTTP,
        filenameHint: String = ""
    ): ParseResult {
        val trimmed = rawText.trim().take(MAX_IMPORT_CHARS)
        if (trimmed.isEmpty()) return ParseResult(emptyList(), 0)

        val lowerHint = filenameHint.lowercase()
        if (lowerHint.endsWith(".json") || trimmed.startsWith("[") || trimmed.startsWith("{")) {
            return parseJsonProxies(trimmed, sourceLabel, defaultProtocol)
        }
        if (trimmed.contains("<tr", ignoreCase = true) || trimmed.contains("<td", ignoreCase = true)) {
            val htmlResult = parseHtmlListingRows(trimmed, sourceLabel, defaultProtocol)
            if (htmlResult.entries.isNotEmpty()) return htmlResult
        }
        val firstLine = trimmed.lineSequence().firstOrNull().orEmpty()
        if (lowerHint.endsWith(".csv") || (firstLine.contains(",") && (
                firstLine.contains("ip", true) ||
                    firstLine.contains("host", true) ||
                    firstLine.contains("port", true) ||
                    firstLine.split(",").size >= 3
                ))
        ) {
            return parseCsvProxies(trimmed, sourceLabel, defaultProtocol)
        }
        return parseFlexibleTextListing(trimmed, sourceLabel, defaultProtocol)
    }

    fun parseCsvProxies(
        csvText: String,
        sourceLabel: String = "CSV Import",
        defaultProtocol: ProxyProtocol = ProxyProtocol.HTTP
    ): ParseResult {
        val lines = csvText.removePrefix("\uFEFF")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.isEmpty()) return ParseResult(emptyList(), 0)

        val headerCells = splitCsvRow(lines.first()).map { it.lowercase() }
        val hasHeader = headerCells.any { it in setOf("ip", "host", "address", "endpoint", "port") }

        fun findCol(vararg names: String): Int = headerCells.indexOfFirst { it in names }

        val hostIdx = if (hasHeader) findCol("ip", "host", "address", "server") else 0
        val portIdx = if (hasHeader) findCol("port") else 1
        val protoIdx = if (hasHeader) findCol("protocol", "type", "scheme") else 2
        val countryIdx = if (hasHeader) findCol("country", "country_code", "cc", "location") else 3
        val anonIdx = if (hasHeader) findCol("anonymity", "anon") else 4
        val labelIdx = if (hasHeader) findCol("label", "name") else -1
        val endpointIdx = if (hasHeader) findCol("endpoint", "proxy") else -1

        val entries = mutableListOf<ProxyEntry>()
        val seen = mutableSetOf<String>()
        var skipped = 0

        val dataRows = if (hasHeader) lines.drop(1) else lines
        dataRows.forEach { rowText ->
            val cols = splitCsvRow(rowText)
            val protoText = cols.getOrNull(protoIdx).orEmpty()
            val countryText = normalizeCountry(cols.getOrNull(countryIdx).orEmpty())
            val anonText = cols.getOrNull(anonIdx).orEmpty().take(32)
            val labelText = cols.getOrNull(labelIdx).orEmpty().take(80)

            val parsed = when {
                endpointIdx >= 0 && cols.getOrNull(endpointIdx)?.contains(":") == true -> {
                    parseSingleProxy(
                        cols[endpointIdx],
                        sourceLabel,
                        parseProtocol(protoText, defaultProtocol),
                        countryText
                    )?.copy(anonymity = anonText, label = labelText)
                }
                hostIdx >= 0 && portIdx >= 0 && hostIdx < cols.size && portIdx < cols.size -> {
                    val host = cols[hostIdx].trim().lowercase()
                    val port = cols[portIdx].trim().toIntOrNull()
                    if (host.isBlank() || port == null || port !in 1..65535 || SecurityGuards.isDisallowedMetadataHost(host)) {
                        null
                    } else {
                        ProxyEntry(
                            host = host,
                            port = port,
                            protocol = parseProtocol(protoText, defaultProtocol),
                            country = countryText,
                            anonymity = anonText,
                            label = labelText,
                            source = sourceLabel
                        )
                    }
                }
                cols.size == 1 -> parseSingleProxy(cols[0], sourceLabel, defaultProtocol, countryText)
                else -> null
            }

            if (parsed != null) {
                val key = "${parsed.protocol.scheme}://${parsed.host}:${parsed.port}"
                if (seen.add(key)) entries.add(parsed)
            } else {
                skipped++
            }
        }
        return ParseResult(entries, skipped)
    }

    private fun parseJsonProxies(
        jsonText: String,
        sourceLabel: String,
        defaultProtocol: ProxyProtocol
    ): ParseResult {
        val entries = mutableListOf<ProxyEntry>()
        val seen = mutableSetOf<String>()
        var skipped = 0
        try {
            val array: JSONArray = when {
                jsonText.startsWith("[") -> JSONArray(jsonText)
                else -> {
                    val obj = JSONObject(jsonText)
                    obj.optJSONArray("proxies")
                        ?: obj.optJSONArray("data")
                        ?: obj.optJSONArray("results")
                        ?: obj.optJSONArray("list")
                        ?: JSONArray().put(obj)
                }
            }
            for (i in 0 until array.length()) {
                val item = array.opt(i)
                val parsed = when (item) {
                    is String -> parseSingleProxy(item, sourceLabel, defaultProtocol)
                    is JSONObject -> {
                        val endpoint = item.optString("endpoint")
                        val proto = parseProtocol(item.optString("protocol").ifBlank { item.optString("type") }, defaultProtocol)
                        val country = normalizeCountry(item.optString("country").ifBlank { item.optString("country_code") })
                        val anon = item.optString("anonymity").take(32)
                        val label = item.optString("label").ifBlank { item.optString("name") }.take(80)
                        if (endpoint.isNotBlank()) {
                            parseSingleProxy(endpoint, sourceLabel, proto, country)?.copy(anonymity = anon, label = label)
                        } else {
                            val host = item.optString("ip").ifBlank { item.optString("host") }.trim().lowercase()
                            val port = item.optInt("port", -1)
                            if (host.isBlank() || port !in 1..65535 || SecurityGuards.isDisallowedMetadataHost(host)) null
                            else ProxyEntry(
                                host = host,
                                port = port,
                                protocol = proto,
                                country = country,
                                anonymity = anon,
                                label = label,
                                source = sourceLabel
                            )
                        }
                    }
                    else -> null
                }
                if (parsed != null) {
                    val key = "${parsed.protocol.scheme}://${parsed.host}:${parsed.port}"
                    if (seen.add(key)) entries.add(parsed)
                } else {
                    skipped++
                }
            }
        } catch (_: Exception) {
            return ParseResult(emptyList(), 1)
        }
        return ParseResult(entries, skipped)
    }

    private fun parseHtmlListingRows(
        html: String,
        sourceLabel: String,
        defaultProtocol: ProxyProtocol
    ): ParseResult {
        val entries = mutableListOf<ProxyEntry>()
        val seen = mutableSetOf<String>()
        val rowRegex = Regex("""<tr[^>]*>(.*?)</tr>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val epRegex = Regex("""\b((?:\d{1,3}\.){3}\d{1,3}|[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+):(\d{2,5})\b""")
        val protoRegex = Regex("""\b(socks5|https|http)\b""", RegexOption.IGNORE_CASE)
        val ccRegex = Regex("""\b([A-Z]{2})\b""")

        rowRegex.findAll(html).forEach { match ->
            val clean = match.groupValues[1]
                .replace(Regex("""<[^>]+>"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            val ep = epRegex.find(clean) ?: return@forEach
            val host = ep.groupValues[1].lowercase()
            val port = ep.groupValues[2].toIntOrNull() ?: return@forEach
            if (port !in 1..65535 || SecurityGuards.isDisallowedMetadataHost(host)) return@forEach
            val proto = parseProtocol(protoRegex.find(clean)?.groupValues?.get(1).orEmpty(), defaultProtocol)
            val cc = ccRegex.find(clean)?.groupValues?.get(1)?.takeIf { it !in setOf("IP", "OK", "NO") } ?: "UNKNOWN"
            val key = "${proto.scheme}://$host:$port"
            if (seen.add(key)) {
                entries.add(ProxyEntry(host = host, port = port, protocol = proto, country = cc, source = sourceLabel))
            }
        }
        return ParseResult(entries, 0)
    }

    private fun parseFlexibleTextListing(
        rawText: String,
        sourceLabel: String,
        defaultProtocol: ProxyProtocol
    ): ParseResult {
        val entries = mutableListOf<ProxyEntry>()
        val seen = mutableSetOf<String>()
        var skipped = 0
        val epRegex = Regex("""\b((?:\d{1,3}\.){3}\d{1,3}|[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+):(\d{2,5})\b""")
        val protoRegex = Regex("""\b(socks5|https|http)\b""", RegexOption.IGNORE_CASE)
        val ccRegex = Regex("""(?:\s|\t|\|)([A-Z]{2})(?:\s|\t|\||$)""")

        rawText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
            .forEach { line ->
                val direct = parseSingleProxy(line, sourceLabel, defaultProtocol)
                val parsed = if (direct != null) {
                    direct
                } else {
                    val ep = epRegex.find(line)
                    if (ep != null) {
                        val host = ep.groupValues[1].lowercase()
                        val port = ep.groupValues[2].toIntOrNull()
                        if (port != null && port in 1..65535 && !SecurityGuards.isDisallowedMetadataHost(host)) {
                            val proto = parseProtocol(protoRegex.find(line)?.groupValues?.get(1).orEmpty(), defaultProtocol)
                            val cc = ccRegex.find(line)?.groupValues?.get(1) ?: "UNKNOWN"
                            ProxyEntry(host = host, port = port, protocol = proto, country = cc, source = sourceLabel)
                        } else null
                    } else null
                }

                if (parsed != null) {
                    val key = "${parsed.protocol.scheme}://${parsed.host}:${parsed.port}"
                    if (seen.add(key)) entries.add(parsed)
                } else {
                    skipped++
                }
            }
        return ParseResult(entries, skipped)
    }

    fun parseSingleProxy(
        rawLine: String,
        sourceLabel: String = "User List",
        defaultProtocol: ProxyProtocol = ProxyProtocol.HTTP,
        defaultCountry: String = "UNKNOWN"
    ): ProxyEntry? {
        var working = rawLine.trim()
        if (working.isEmpty()) return null

        var protocol = defaultProtocol
        val schemeSplit = working.split("://", limit = 2)
        if (schemeSplit.size == 2) {
            protocol = when (schemeSplit[0].lowercase()) {
                "http" -> ProxyProtocol.HTTP
                "https" -> ProxyProtocol.HTTPS
                "socks5", "socks" -> ProxyProtocol.SOCKS5
                else -> return null
            }
            working = schemeSplit[1]
        }

        working = working.substringBefore("/").trim()

        var hasAuth = false
        if (working.contains("@")) {
            // Strip credentials immediately so plaintext passwords are never saved or logged
            hasAuth = true
            working = working.substringAfterLast("@")
        }

        val hostPort = working.split(":")
        val host: String
        val port: Int
        when (hostPort.size) {
            2 -> {
                host = hostPort[0].trim().lowercase()
                port = hostPort[1].trim().toIntOrNull() ?: return null
            }
            4 -> {
                host = hostPort[0].trim().lowercase()
                port = hostPort[1].trim().toIntOrNull() ?: return null
                hasAuth = true
            }
            else -> return null
        }

        if (host.isBlank() || host.contains(" ") || port !in 1..65535) return null
        if (SecurityGuards.isDisallowedMetadataHost(host)) return null

        return ProxyEntry(
            host = host,
            port = port,
            protocol = protocol,
            country = normalizeCountry(defaultCountry),
            hasAuth = hasAuth,
            source = sourceLabel
        )
    }

    suspend fun checkConnectivity(entry: ProxyEntry): ProxyEntry = withContext(Dispatchers.IO) {
        val timestamp = formatNow()
        if (SecurityGuards.isDisallowedMetadataHost(entry.host)) {
            return@withContext entry.copy(
                status = ProxyStatus.FAILED,
                latencyMs = null,
                lastCheckedAt = timestamp,
                errorDetail = "Restricted metadata address blocked"
            )
        }

        val startNanos = System.nanoTime()
        try {
            Socket().use { socket ->
                socket.soTimeout = CONNECT_TIMEOUT_MS
                socket.connect(InetSocketAddress(entry.host, entry.port), CONNECT_TIMEOUT_MS)
                val out = socket.getOutputStream()
                val inp = socket.getInputStream()

                when (entry.protocol) {
                    ProxyProtocol.HTTP, ProxyProtocol.HTTPS -> {
                        val probe = (
                            "CONNECT example.com:443 HTTP/1.1\r\n" +
                                "Host: example.com:443\r\n" +
                                "Proxy-Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.US_ASCII)
                        out.write(probe)
                        out.flush()
                        val lineBytes = StringBuilder()
                        while (lineBytes.length < 256) {
                            val b = inp.read()
                            if (b == -1) break
                            if (b == '\n'.code) break
                            if (b != '\r'.code) lineBytes.append(b.toChar())
                        }
                        val banner = lineBytes.toString().trim()
                        val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
                        when {
                            !banner.startsWith("HTTP/") -> entry.copy(
                                status = ProxyStatus.FAILED,
                                latencyMs = elapsedMs,
                                lastCheckedAt = timestamp,
                                errorDetail = "Unsupported/invalid HTTP proxy reply"
                            )
                            banner.contains(" 407 ") || banner.contains("407 Proxy") || banner.contains(" 401 ") || banner.contains(" 403 ") -> entry.copy(
                                status = ProxyStatus.FAILED,
                                latencyMs = elapsedMs,
                                lastCheckedAt = timestamp,
                                hasAuth = true,
                                errorDetail = "Auth required/expired (${banner.take(28)})"
                            )
                            else -> entry.copy(
                                status = ProxyStatus.WORKING,
                                latencyMs = elapsedMs,
                                lastCheckedAt = timestamp,
                                errorDetail = null
                            )
                        }
                    }

                    ProxyProtocol.SOCKS5 -> {
                        // RFC 1928 greeting: VER=5, NMETHODS=2, NO_AUTH(0x00), USER_PASS(0x02)
                        out.write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
                        out.flush()
                        val ver = inp.read()
                        val method = inp.read()
                        val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
                        when {
                            ver != 0x05 || method < 0 -> entry.copy(
                                status = ProxyStatus.FAILED,
                                latencyMs = elapsedMs,
                                lastCheckedAt = timestamp,
                                errorDetail = "Unsupported: non-SOCKS5 reply"
                            )
                            method == 0x02 -> entry.copy(
                                status = ProxyStatus.FAILED,
                                latencyMs = elapsedMs,
                                lastCheckedAt = timestamp,
                                hasAuth = true,
                                errorDetail = "SOCKS5 auth required"
                            )
                            method == 0xFF -> entry.copy(
                                status = ProxyStatus.FAILED,
                                latencyMs = elapsedMs,
                                lastCheckedAt = timestamp,
                                hasAuth = true,
                                errorDetail = "SOCKS5 rejected auth methods"
                            )
                            else -> entry.copy(
                                status = ProxyStatus.WORKING,
                                latencyMs = elapsedMs,
                                lastCheckedAt = timestamp,
                                errorDetail = null
                            )
                        }
                    }
                }
            }
        } catch (e: Exception) {
            val detail = when (e) {
                is java.net.SocketTimeoutException -> "Timeout (${CONNECT_TIMEOUT_MS}ms)"
                is java.net.UnknownHostException -> "DNS lookup failed"
                is java.net.ConnectException -> "Connection refused"
                else -> SecurityGuards.maskProxyCredentials(e.message?.take(60) ?: "Unreachable")
            }
            entry.copy(
                status = ProxyStatus.FAILED,
                latencyMs = null,
                lastCheckedAt = timestamp,
                errorDetail = detail
            )
        }
    }

    suspend fun importFromProxyDbPublicUrl(
        rawUrl: String,
        defaultProtocol: ProxyProtocol = ProxyProtocol.HTTP
    ): FeedImportResult = withContext(Dispatchers.IO) {
        val target = rawUrl.trim().ifBlank { "https://proxydb.net/" }
        val host = try {
            val uri = URI(target)
            if (uri.scheme?.lowercase() != "https") {
                return@withContext FeedImportResult(
                    success = false,
                    message = "ProxyDB URL must use https://proxydb.net/."
                )
            }
            uri.host?.lowercase().orEmpty()
        } catch (_: Exception) {
            return@withContext FeedImportResult(success = false, message = "Invalid ProxyDB URL syntax.")
        }

        if (host !in PERMITTED_PROXYDB_HOSTS) {
            return@withContext FeedImportResult(
                success = false,
                message = "ProxyDB import URL must point to https://proxydb.net/."
            )
        }

        val nowMs = System.currentTimeMillis()
        val elapsedSinceLast = nowMs - lastProxyDbFetchAtMs
        if (lastProxyDbFetchAtMs > 0L && elapsedSinceLast < PROXYDB_COOLDOWN_MS) {
            val waitSec = ((PROXYDB_COOLDOWN_MS - elapsedSinceLast) / 1000L).coerceAtLeast(1L)
            return@withContext FeedImportResult(
                success = false,
                message = "ProxyDB rate-limit cooldown: wait ${waitSec}s before refreshing again, or import TXT/CSV/JSON below."
            )
        }
        lastProxyDbFetchAtMs = nowMs

        try {
            val request = Request.Builder()
                .url(target)
                .header("User-Agent", "TabPulseQA-ManualImport/1.0")
                .header("Accept", "text/html,text/plain,application/json;q=0.9")
                .build()

            feedHttpClient.newCall(request).execute().use { response ->
                if (response.code in listOf(403, 429, 503)) {
                    return@withContext FeedImportResult(
                        success = false,
                        message = "ProxyDB returned HTTP ${response.code}. Open proxydb.net in your browser and paste or upload the TXT/CSV export below."
                    )
                }
                if (!response.isSuccessful) {
                    return@withContext FeedImportResult(
                        success = false,
                        message = "ProxyDB returned HTTP ${response.code}."
                    )
                }
                val body = response.body?.string()?.take(MAX_IMPORT_CHARS).orEmpty()
                val parsed = parseImportedContent(body, "ProxyDB Public", defaultProtocol)
                if (parsed.entries.isEmpty()) {
                    FeedImportResult(
                        success = false,
                        message = "No public proxy rows detected (may require browser rendering). Export TXT/CSV from proxydb.net and import it directly."
                    )
                } else {
                    FeedImportResult(
                        success = true,
                        entries = parsed.entries,
                        message = "Imported ${parsed.entries.size} proxies from ProxyDB public listing (${parsed.skippedLines} skipped)."
                    )
                }
            }
        } catch (e: Exception) {
            FeedImportResult(
                success = false,
                message = "ProxyDB fetch failed: ${SecurityGuards.maskProxyCredentials(e.message?.take(70) ?: "network error")}"
            )
        }
    }

    suspend fun importFromAuthorizedFeedUrl(
        rawUrl: String,
        defaultProtocol: ProxyProtocol = ProxyProtocol.HTTP
    ): FeedImportResult = withContext(Dispatchers.IO) {
        val validation = SecurityGuards.validateFeedUrl(rawUrl)
        if (!validation.isValid || validation.normalizedUrl == null) {
            return@withContext FeedImportResult(
                success = false,
                message = validation.errorMessage ?: "Invalid feed URL"
            )
        }

        try {
            val request = Request.Builder()
                .url(validation.normalizedUrl)
                .header("Accept", "text/plain, text/csv, application/json;q=0.9")
                .header("User-Agent", "TabPulseQA-FeedImporter/1.0")
                .build()

            feedHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext FeedImportResult(
                        success = false,
                        message = "Feed returned HTTP ${response.code}"
                    )
                }
                val body = response.body?.string()?.take(MAX_IMPORT_CHARS).orEmpty()
                val parsed = parseImportedContent(
                    rawText = body,
                    sourceLabel = "Authorized Feed",
                    defaultProtocol = defaultProtocol,
                    filenameHint = validation.normalizedUrl
                )
                if (parsed.entries.isEmpty()) {
                    FeedImportResult(
                        success = false,
                        message = "No valid proxy entries found in feed response."
                    )
                } else {
                    FeedImportResult(
                        success = true,
                        entries = parsed.entries,
                        message = "Imported ${parsed.entries.size} proxies (${parsed.skippedLines} skipped)."
                    )
                }
            }
        } catch (e: Exception) {
            FeedImportResult(
                success = false,
                message = "Feed fetch failed: ${SecurityGuards.maskProxyCredentials(e.message?.take(70) ?: "network error")}"
            )
        }
    }

    private fun parseProtocol(raw: String, fallback: ProxyProtocol): ProxyProtocol {
        return when (raw.trim().lowercase()) {
            "http" -> ProxyProtocol.HTTP
            "https" -> ProxyProtocol.HTTPS
            "socks5", "socks" -> ProxyProtocol.SOCKS5
            else -> fallback
        }
    }

    private fun normalizeCountry(raw: String): String {
        val letters = raw.trim().uppercase().filter { it in 'A'..'Z' }
        return when {
            letters.length == 2 -> letters
            raw.isNotBlank() -> raw.trim().uppercase().take(16)
            else -> "UNKNOWN"
        }
    }

    private fun splitCsvRow(line: String): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        current.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == ',' && !inQuotes -> {
                    result.add(current.toString().trim())
                    current.clear()
                }
                else -> current.append(ch)
            }
            i++
        }
        result.add(current.toString().trim())
        return result
    }

    private fun formatNow(): String {
        return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
    }
}

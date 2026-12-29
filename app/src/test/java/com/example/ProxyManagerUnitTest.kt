package com.example

import com.example.data.ProxyChecker
import com.example.data.SecurityGuards
import com.example.model.ProxyProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyManagerUnitTest {

    @Test
    fun `maskProxyCredentials redacts url and colon credentials`() {
        assertEquals(
            "http://***:***@198.51.100.10:8080 failed",
            SecurityGuards.maskProxyCredentials("http://alice:secret123@198.51.100.10:8080 failed")
        )
        assertEquals(
            "bad 198.51.100.11:3128:***",
            SecurityGuards.maskProxyCredentials("bad 198.51.100.11:3128:bob:hunter2")
        )
    }

    @Test
    fun `parseSingleProxy supports http https socks5 and strips auth`() {
        val http = ProxyChecker.parseSingleProxy("http://user:pw@198.51.100.1:8080")
        assertNotNull(http)
        assertEquals(ProxyProtocol.HTTP, http!!.protocol)
        assertTrue(http.hasAuth)
        assertFalse(http.displayEndpoint.contains("pw"))

        val https = ProxyChecker.parseSingleProxy("https://198.51.100.2:8443")
        assertEquals(ProxyProtocol.HTTPS, https!!.protocol)

        val socks = ProxyChecker.parseSingleProxy("socks5://198.51.100.3:1080")
        assertEquals(ProxyProtocol.SOCKS5, socks!!.protocol)

        assertNull(ProxyChecker.parseSingleProxy("http://169.254.169.254:80"))
    }

    @Test
    fun `parseImportedContent handles csv and proxydb html rows`() {
        val csv = """
            ip,port,protocol,country,anonymity
            198.51.100.10,8080,http,US,Elite
            198.51.100.11,1080,socks5,DE,Anonymous
        """.trimIndent()
        val csvResult = ProxyChecker.parseImportedContent(csv, "CSV Import", filenameHint = "list.csv")
        assertEquals(2, csvResult.entries.size)
        assertEquals(0, csvResult.skippedLines)
        assertEquals("DE", csvResult.entries[1].country)
        assertEquals(ProxyProtocol.SOCKS5, csvResult.entries[1].protocol)

        val html = "<table><tr><td>203.0.113.20:8080</td><td>HTTP</td><td>SG</td></tr></table>"
        val htmlResult = ProxyChecker.parseImportedContent(html, "ProxyDB Public")
        assertEquals(1, htmlResult.entries.size)
        assertEquals("SG", htmlResult.entries[0].country)
    }

    @Test
    fun `isBlockedAdRequest keeps third party ad networks blocked`() {
        assertTrue(SecurityGuards.isBlockedAdRequest("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"))
        assertTrue(SecurityGuards.isBlockedAdRequest("https://securepubads.g.doubleclick.net/tag/js/gpt.js"))
        assertFalse(SecurityGuards.isBlockedAdRequest("https://example.com/"))
        // Even if someone mistakenly puts doubleclick as staging origin, it stays blocked
        assertTrue(
            SecurityGuards.isBlockedAdRequest(
                "https://doubleclick.net/ad",
                allowlistedStagingOrigin = "https://doubleclick.net"
            )
        )
    }
}

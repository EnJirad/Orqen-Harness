package com.jarves.mh.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Security tests for the OWIE URL guard. Pure JVM, no Android runtime required.
 *
 * NOTE: these were written but NOT executed in this environment (no Gradle/Android SDK run
 * was possible on the device). Do not treat them as passing until `gradlew testDebugUnitTest`
 * has actually been run.
 */
class WebUrlGuardTest {

    @Test
    fun acceptsPublicHttpsUrl() {
        val url = WebUrlGuard.validate("https://example.com/docs/page")
        assertEquals("https", url.protocol)
        assertEquals("example.com", url.host)
    }

    @Test
    fun stripsFragment() {
        assertEquals(
            "https://example.com/a?b=1",
            WebUrlGuard.validate("https://example.com/a?b=1#section").toString(),
        )
    }

    @Test
    fun rejectsUnsafeSchemes() {
        listOf("file:///etc/passwd", "ftp://example.com", "javascript:alert(1)", "data:text/html,x")
            .forEach { raw ->
                val failed = runCatching { WebUrlGuard.validate(raw) }.isFailure
                assertTrue("expected rejection for $raw", failed)
            }
    }

    @Test
    fun rejectsLoopbackAndPrivateHosts() {
        listOf(
            "http://localhost:8080/",
            "http://127.0.0.1/",
            "http://10.1.2.3/",
            "http://192.168.1.1/",
            "http://169.254.169.254/latest/meta-data/",
            "http://172.16.0.5/",
        ).forEach { raw ->
            val failed = runCatching { WebUrlGuard.validate(raw) }.isFailure
            assertTrue("expected SSRF rejection for $raw", failed)
        }
    }

    @Test
    fun allowsPublicIpLiteral() {
        WebUrlGuard.validate("http://93.184.216.34/")
    }

    @Test
    fun classifiesAddresses() {
        assertTrue(WebUrlGuard.isBlockedIp("127.0.0.1"))
        assertTrue(WebUrlGuard.isBlockedIp("10.0.0.1"))
        assertTrue(WebUrlGuard.isBlockedIp("169.254.169.254"))
        assertTrue(WebUrlGuard.isBlockedIp("::1"))
        assertFalse(WebUrlGuard.isBlockedIp("93.184.216.34"))
        assertFalse(WebUrlGuard.isBlockedIp("8.8.8.8"))
    }
}

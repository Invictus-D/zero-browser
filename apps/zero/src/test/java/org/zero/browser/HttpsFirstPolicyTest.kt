package org.zero.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wpewebkit.wpeview.WPEResourceError

class HttpsFirstPolicyTest {

    @Test
    fun connectionFailuresMayOfferSameHostHttpFallback() {
        val codes = listOf(
            WPEResourceError.ERROR_UNKNOWN,
            WPEResourceError.ERROR_HOST_LOOKUP,
            WPEResourceError.ERROR_CONNECT,
            WPEResourceError.ERROR_IO,
            WPEResourceError.ERROR_TIMEOUT
        )
        codes.forEach { code ->
            assertTrue(
                "Expected fallback for error $code",
                HttpsFirstPolicy.canOfferHttpFallback(
                    "http://example.com/path",
                    "https://example.com/path",
                    code
                )
            )
        }
    }

    @Test
    fun certificateAndRedirectFailuresNeverOfferAutomaticDowngrade() {
        assertFalse(
            HttpsFirstPolicy.canOfferHttpFallback(
                "http://example.com",
                "https://example.com",
                WPEResourceError.ERROR_FAILED_SSL_HANDSHAKE
            )
        )
        assertFalse(
            HttpsFirstPolicy.canOfferHttpFallback(
                "http://example.com",
                "https://example.com",
                WPEResourceError.ERROR_REDIRECT_LOOP
            )
        )
    }

    @Test
    fun fallbackRequiresSameHostSchemeAndPort() {
        val code = WPEResourceError.ERROR_CONNECT
        assertFalse(HttpsFirstPolicy.canOfferHttpFallback(
            "http://example.com", "https://other.example", code
        ))
        assertFalse(HttpsFirstPolicy.canOfferHttpFallback(
            "http://example.com", "http://example.com", code
        ))
        assertFalse(HttpsFirstPolicy.canOfferHttpFallback(
            "http://example.com:8080", "https://example.com:8443", code
        ))
    }
}

package org.zero.browser

import org.wpewebkit.wpeview.WPEResourceError
import java.net.URI

/** Decides when an HTTPS-first upgrade may offer a user-confirmed HTTP downgrade. */
internal object HttpsFirstPolicy {

    fun canOfferHttpFallback(
        originalHttpUrl: String,
        failedHttpsUrl: String,
        errorCode: Int
    ): Boolean {
        if (errorCode == WPEResourceError.ERROR_FAILED_SSL_HANDSHAKE ||
            errorCode == WPEResourceError.ERROR_REDIRECT_LOOP ||
            errorCode == WPEResourceError.ERROR_UNSUPPORTED_SCHEME
        ) {
            return false
        }

        if (errorCode !in setOf(
                WPEResourceError.ERROR_UNKNOWN,
                WPEResourceError.ERROR_HOST_LOOKUP,
                WPEResourceError.ERROR_CONNECT,
                WPEResourceError.ERROR_IO,
                WPEResourceError.ERROR_TIMEOUT
            )
        ) {
            return false
        }

        val original = runCatching { URI(originalHttpUrl) }.getOrNull() ?: return false
        val failed = runCatching { URI(failedHttpsUrl) }.getOrNull() ?: return false

        return original.scheme.equals("http", ignoreCase = true) &&
            failed.scheme.equals("https", ignoreCase = true) &&
            !original.host.isNullOrBlank() &&
            original.host.equals(failed.host, ignoreCase = true) &&
            original.port == failed.port
    }
}

package org.zero.browser

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Resolves address-bar input without relying on page title or previously displayed URL state.
 *
 * Explicit HTTP(S) URLs must have a valid host. Other explicit URI schemes are rejected instead
 * of being loaded as browser content. Bare dotted hosts are treated as HTTPS URLs; everything
 * else is a search query.
 */
internal object BrowserUrlResolver {

    fun resolve(input: String, searchEngine: String): String? {
        val value = input.trim()
        if (value.isEmpty()) return null

        if (value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true)
        ) {
            val uri = runCatching { URI(value) }.getOrNull() ?: return null
            if (uri.host.isNullOrBlank() ||
                uri.scheme?.lowercase() !in setOf("http", "https")
            ) {
                return null
            }
            return uri.toASCIIString()
        }

        // Do not accidentally turn an unsupported explicit scheme into a web search.
        if (Regex("^[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(value)) {
            return null
        }

        if (value.contains('.') && !value.any(Char::isWhitespace)) {
            val uri = runCatching { URI("https://$value") }.getOrNull()
            if (uri?.host?.isNotBlank() == true) {
                return uri.toASCIIString()
            }
            return null
        }

        val query = URLEncoder.encode(value, StandardCharsets.UTF_8.name())
        return when (searchEngine) {
            "google" -> "https://www.google.com/search?q=$query"
            "wikipedia" -> "https://en.wikipedia.org/w/index.php?search=$query"
            "bing" -> "https://www.bing.com/search?q=$query"
            "duckduckgo" -> "https://duckduckgo.com/?q=$query"
            "yahoo" -> "https://search.yahoo.com/search?p=$query"
            else -> "https://search.brave.com/search?q=$query"
        }
    }

    /**
     * Formats a page URL for display in the unfocused address bar: host only, without
     * scheme, leading "www.", port, or path/query/fragment.
     */
    fun formatDisplayHost(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("about:blank", ignoreCase = true)) {
            return ""
        }

        val parsedHost = runCatching { URI(trimmed).host }.getOrNull()?.takeIf { it.isNotBlank() }
        val host = parsedHost ?: run {
            val withoutScheme = trimmed.replace(Regex("^[A-Za-z][A-Za-z0-9+.-]*://"), "")
            val authority = withoutScheme
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringAfterLast('@')
            if (authority.startsWith("[")) {
                authority.substringBefore(']') + if (']' in authority) "]" else ""
            } else {
                authority.substringBefore(':')
            }
        }

        if (host.isBlank()) return trimmed

        val cleanedHost = sanitizeDisplayHost(host)
        return if (cleanedHost.startsWith("www.", ignoreCase = true) && cleanedHost.indexOf('.', 4) > 4) {
            cleanedHost.substring(4)
        } else {
            cleanedHost
        }
    }

    /**
     * Strips bidi/zero-width spoofing characters and converts suspicious non-ASCII/mixed-script
     * IDN hosts to Punycode (`xn--...`) to mitigate homograph attacks.
     */
    internal fun sanitizeDisplayHost(host: String): String {
        val noBidi = host.replace(Regex("[\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF]"), "")
        val hasNonAscii = noBidi.any { it.code > 0x7F }
        if (!hasNonAscii) return noBidi

        val hasLatin = noBidi.any { ch ->
            val block = Character.UnicodeBlock.of(ch)
            block == Character.UnicodeBlock.BASIC_LATIN ||
                block == Character.UnicodeBlock.LATIN_1_SUPPLEMENT ||
                block == Character.UnicodeBlock.LATIN_EXTENDED_A ||
                block == Character.UnicodeBlock.LATIN_EXTENDED_B
        }
        val scripts = noBidi
            .filter { it.code > 0x7F && Character.isLetter(it) }
            .map { Character.UnicodeScript.of(it.code) }
            .toSet()

        val suspiciousMixedScript = (hasLatin && scripts.isNotEmpty()) || scripts.size > 1
        val hasConfusableScript = scripts.any { script ->
            script == Character.UnicodeScript.CYRILLIC ||
                script == Character.UnicodeScript.GREEK ||
                script == Character.UnicodeScript.CHEROKEE ||
                script == Character.UnicodeScript.ARMENIAN
        }
        return if (suspiciousMixedScript || hasConfusableScript) {
            runCatching { java.net.IDN.toASCII(noBidi, java.net.IDN.ALLOW_UNASSIGNED) }
                .getOrDefault(noBidi)
        } else {
            noBidi
        }
    }

    /**
     * Returns true when [rawUrl] targets a YouTube domain that benefits from WPE WebKit's native
     * AppleWebKit User-Agent rather than spoofing Chromium/Chrome tokens.
     */
    fun isYouTubeHost(rawUrl: String?): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val host = runCatching { URI(trimmed).host }.getOrNull()?.lowercase()?.trimEnd('.')
            ?: return false
        return host == "youtube.com" ||
            host.endsWith(".youtube.com") ||
            host == "youtu.be" ||
            host == "youtube-nocookie.com" ||
            host.endsWith(".youtube-nocookie.com")
    }

    /**
     * Selects the User-Agent string appropriate for [url] and [desktopSite]. YouTube domains use
     * a genuine WebKit UA matching WPE WebKit's rendering/media stack so YouTube serves compatible
     * player scripts and touch controls.
     */
    fun selectUserAgent(
        url: String?,
        desktopSite: Boolean,
        mobileDefaultUa: String,
        desktopDefaultUa: String,
        mobileWebKitUa: String,
        desktopWebKitUa: String
    ): String {
        val useWebKitUa = isYouTubeHost(url)
        return when {
            desktopSite && useWebKitUa -> desktopWebKitUa
            desktopSite -> desktopDefaultUa
            useWebKitUa -> mobileWebKitUa
            else -> mobileDefaultUa
        }
    }
}

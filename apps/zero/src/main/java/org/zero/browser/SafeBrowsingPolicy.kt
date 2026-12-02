package org.zero.browser

import java.net.URI

/**
 * Privacy-preserving local Safe Browsing check.
 * Evaluates main-frame HTTP(S) hosts locally without sending browsing URLs to external servers.
 */
internal object SafeBrowsingPolicy {

    private val knownThreatHosts = setOf(
        "testsafebrowsing.appspot.com",
        "malware.testing.google.test",
        "ianfette.org",
        "phishing.testing.google.test"
    )

    @Volatile
    private var dynamicThreatHosts: Set<String> = emptySet()

    fun updateDynamicThreatHosts(hosts: Set<String>) {
        dynamicThreatHosts = hosts
    }

    private val suspiciousBrandTokens = setOf(
        "paypal", "apple", "icloud", "microsoft", "office365", "google", "gmail",
        "amazon", "netflix", "metamask", "coinbase", "binance", "ledger"
    )

    private val suspiciousActionTokens = setOf(
        "login", "verify", "secure", "update", "wallet", "recover", "suspend", "confirm"
    )

    fun isThreatUrl(rawUrl: String?, bypassedHosts: Set<String> = emptySet()): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false

        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (host in bypassedHosts) return false

        if (matchesDomainSet(host, knownThreatHosts) || matchesDomainSet(host, dynamicThreatHosts)) {
            return true
        }

        // Detect obvious credential-harvesting lookalike subdomains like paypal-verify-account.evil.tld
        val labels = host.split('.').filter { it.isNotEmpty() }
        if (labels.size >= 2) {
            val registrable = "${labels[labels.size - 2]}.${labels[labels.size - 1]}"
            val hasBrandToken = labels.any { label ->
                suspiciousBrandTokens.any { brand -> label.contains(brand) }
            }
            val hasActionToken = labels.any { label ->
                suspiciousActionTokens.any { action -> label.contains(action) }
            }
            val isOfficialBrandDomain = suspiciousBrandTokens.any { brand ->
                registrable.startsWith("$brand.")
            }
            if (hasBrandToken && hasActionToken && !isOfficialBrandDomain && labels.any { it.contains('-') }) {
                return true
            }
        }
        return false
    }

    private fun matchesDomainSet(host: String, domains: Set<String>): Boolean {
        var current = host
        while (current.isNotEmpty()) {
            if (current in domains) return true
            val dot = current.indexOf('.')
            if (dot < 0 || dot == current.lastIndex) break
            current = current.substring(dot + 1)
        }
        return false
    }
}

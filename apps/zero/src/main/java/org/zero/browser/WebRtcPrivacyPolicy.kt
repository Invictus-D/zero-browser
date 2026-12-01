package org.zero.browser

/**
 * Pure policy helpers for WebRTC IP-leak sanitization and DNS/STUN probe mitigation.
 */
internal object WebRtcPrivacyPolicy {

    const val MODE_BLOCK = "block"
    const val MODE_MASK_IP = "mask_ip"
    const val MODE_ALLOW = "allow"

    private val candidateIpTypeRegex =
        Regex("""typ\s+(host|srflx|prflx)\b""", RegexOption.IGNORE_CASE)
    private val connectionLineRegex =
        Regex("""^(c=IN\s+IP[46]\s+)\S+(.*)$""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
    private val originAddressRegex =
        Regex("""^(o=\S+\s+\S+\s+\S+\s+IN\s+IP[46]\s+)\S+(.*)$""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))

    fun normalizeMode(rawMode: String?, legacyBlockWebRtc: Boolean): String {
        return when (rawMode) {
            MODE_BLOCK, MODE_MASK_IP, MODE_ALLOW -> rawMode
            else -> if (legacyBlockWebRtc) MODE_BLOCK else MODE_MASK_IP
        }
    }

    /**
     * Returns true when an ICE candidate exposes direct host LAN IPs or STUN server-reflexive/peer-reflexive IPs.
     */
    fun isLeakyIceCandidate(candidateLine: String): Boolean {
        val trimmed = candidateLine.trim()
        if (trimmed.isEmpty()) return false
        return candidateIpTypeRegex.containsMatchIn(trimmed)
    }

    /**
     * Strips leaky ICE candidate lines (`typ host`, `typ srflx`, `typ prflx`) and masks SDP connection/origin IPs,
     * preserving relay candidates when TURN relay media is used.
     */
    fun redactSdpIpLeaks(sdp: String): String {
        if (sdp.isEmpty()) return sdp
        val lines = sdp.lines().filterNot { line ->
            val trimmed = line.trim()
            (trimmed.startsWith("a=candidate:", ignoreCase = true) ||
                trimmed.startsWith("candidate:", ignoreCase = true)) &&
                isLeakyIceCandidate(trimmed)
        }
        val joined = lines.joinToString("\r\n")
        val noConn = connectionLineRegex.replace(joined) { match ->
            "${match.groupValues[1]}0.0.0.0${match.groupValues[2]}"
        }
        return originAddressRegex.replace(noConn) { match ->
            "${match.groupValues[1]}0.0.0.0${match.groupValues[2]}"
        }
    }

    /**
     * Filters STUN URLs when STUN probing is disallowed to prevent direct UDP STUN IP discovery.
     */
    fun filterIceServerUrls(urls: List<String>, allowStunServers: Boolean): List<String> {
        if (allowStunServers) return urls
        return urls.filterNot { url ->
            val lower = url.trim().lowercase()
            lower.startsWith("stun:") || lower.startsWith("stuns:")
        }
    }
}

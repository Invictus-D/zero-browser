package org.zero.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebRtcPrivacyPolicyTest {

    @Test
    fun normalizeModeHonorsExplicitModesAndLegacyFallback() {
        assertEquals(WebRtcPrivacyPolicy.MODE_BLOCK, WebRtcPrivacyPolicy.normalizeMode("block", false))
        assertEquals(WebRtcPrivacyPolicy.MODE_MASK_IP, WebRtcPrivacyPolicy.normalizeMode("mask_ip", true))
        assertEquals(WebRtcPrivacyPolicy.MODE_ALLOW, WebRtcPrivacyPolicy.normalizeMode("allow", true))
        assertEquals(WebRtcPrivacyPolicy.MODE_BLOCK, WebRtcPrivacyPolicy.normalizeMode(null, true))
        assertEquals(WebRtcPrivacyPolicy.MODE_MASK_IP, WebRtcPrivacyPolicy.normalizeMode(null, false))
    }

    @Test
    fun leakyIceCandidatesIdentifyHostSrflxAndPrflxButPreserveRelay() {
        assertTrue(WebRtcPrivacyPolicy.isLeakyIceCandidate("candidate:1 1 udp 2122260223 192.168.1.42 54321 typ host"))
        assertTrue(WebRtcPrivacyPolicy.isLeakyIceCandidate("candidate:2 1 udp 1686052607 203.0.113.9 62000 typ srflx raddr 192.168.1.42 rport 54321"))
        assertTrue(WebRtcPrivacyPolicy.isLeakyIceCandidate("candidate:3 1 udp 1853824767 198.51.100.7 51234 typ prflx"))
        assertFalse(WebRtcPrivacyPolicy.isLeakyIceCandidate("candidate:4 1 udp 41885439 198.51.100.2 3478 typ relay raddr 0.0.0.0 rport 0"))
    }

    @Test
    fun redactSdpStripsLeakyCandidatesAndMasksConnectionAddresses() {
        val rawSdp = listOf(
            "v=0",
            "o=- 12345 2 IN IP4 192.168.1.42",
            "s=-",
            "c=IN IP4 203.0.113.9",
            "a=candidate:1 1 udp 2122260223 192.168.1.42 54321 typ host",
            "a=candidate:2 1 udp 1686052607 203.0.113.9 62000 typ srflx",
            "a=candidate:4 1 udp 41885439 198.51.100.2 3478 typ relay"
        ).joinToString("\r\n")

        val sanitized = WebRtcPrivacyPolicy.redactSdpIpLeaks(rawSdp)
        assertFalse(sanitized.contains("192.168.1.42"))
        assertFalse(sanitized.contains("203.0.113.9"))
        assertFalse(sanitized.contains("typ host"))
        assertFalse(sanitized.contains("typ srflx"))
        assertTrue(sanitized.contains("o=- 12345 2 IN IP4 0.0.0.0"))
        assertTrue(sanitized.contains("c=IN IP4 0.0.0.0"))
        assertTrue(sanitized.contains("198.51.100.2 3478 typ relay"))
    }

    @Test
    fun filterIceServerUrlsRemovesStunWhenDisallowed() {
        val servers = listOf(
            "stun:stun.l.google.com:19302",
            "stuns:stun.example.org:5349",
            "turn:turn.example.org:3478?transport=udp",
            "turns:turn.example.org:5349"
        )
        assertEquals(
            listOf("turn:turn.example.org:3478?transport=udp", "turns:turn.example.org:5349"),
            WebRtcPrivacyPolicy.filterIceServerUrls(servers, allowStunServers = false)
        )
        assertEquals(servers, WebRtcPrivacyPolicy.filterIceServerUrls(servers, allowStunServers = true))
    }
}

package org.zero.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteShieldPolicyTest {

    @Test
    fun normalizeHostStripsSchemeWwwPortAndPath() {
        assertEquals("example.com", SiteShieldPolicy.normalizeHost("https://www.example.com:8443/login?a=1"))
        assertEquals("docs.example.org", SiteShieldPolicy.normalizeHost("http://docs.example.org/guide"))
        assertNull(SiteShieldPolicy.normalizeHost("about:blank"))
        assertNull(SiteShieldPolicy.normalizeHost("data:text/html,hi"))
    }

    @Test
    fun shieldsDownDisablesPerSiteProtectionsWithoutChangingGlobalDefaults() {
        val shieldsDown = SiteShieldOverride(shieldsUp = false)
        assertFalse(SiteShieldPolicy.effectiveAdblock(true, shieldsDown))
        assertFalse(SiteShieldPolicy.effectiveFingerprinting(true, shieldsDown))
        assertFalse(SiteShieldPolicy.effectiveHttpsFirst(true, shieldsDown))
        assertEquals(
            WebRtcPrivacyPolicy.MODE_ALLOW,
            SiteShieldPolicy.effectiveWebRtcMode(WebRtcPrivacyPolicy.MODE_BLOCK, shieldsDown)
        )
    }

    @Test
    fun granularOverridesTakePrecedenceOverGlobalSettings() {
        val custom = SiteShieldOverride(
            shieldsUp = true,
            adblockEnabled = false,
            fingerprintingReductionEnabled = true,
            webRtcMode = WebRtcPrivacyPolicy.MODE_MASK_IP,
            httpsFirstEnabled = false
        )
        assertFalse(SiteShieldPolicy.effectiveAdblock(true, custom))
        assertTrue(SiteShieldPolicy.effectiveFingerprinting(false, custom))
        assertFalse(SiteShieldPolicy.effectiveHttpsFirst(true, custom))
        assertEquals(
            WebRtcPrivacyPolicy.MODE_MASK_IP,
            SiteShieldPolicy.effectiveWebRtcMode(WebRtcPrivacyPolicy.MODE_BLOCK, custom)
        )
    }
}

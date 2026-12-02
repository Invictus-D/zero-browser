package org.zero.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeBrowsingPolicyTest {

    @Test
    fun knownThreatHostsAreFlaggedAndBypassable() {
        assertTrue(SafeBrowsingPolicy.isThreatUrl("https://testsafebrowsing.appspot.com/s/phishing.html"))
        assertTrue(SafeBrowsingPolicy.isThreatUrl("https://sub.malware.testing.google.test/bin"))
        assertFalse(
            SafeBrowsingPolicy.isThreatUrl(
                "https://testsafebrowsing.appspot.com/s/phishing.html",
                bypassedHosts = setOf("testsafebrowsing.appspot.com")
            )
        )
    }

    @Test
    fun lookalikePhishingDomainsAreFlaggedWhileLegitimateDomainsPass() {
        assertTrue(SafeBrowsingPolicy.isThreatUrl("https://paypal-verify-login.example-phish.com/auth"))
        assertFalse(SafeBrowsingPolicy.isThreatUrl("https://www.paypal.com/signin"))
        assertFalse(SafeBrowsingPolicy.isThreatUrl("https://accounts.google.com/ServiceLogin"))
        assertFalse(SafeBrowsingPolicy.isThreatUrl("https://github.com/login"))
    }

    @Test
    fun dynamicThreatFeedHostsAreMatchedAndCanBeUpdated() {
        try {
            SafeBrowsingPolicy.updateDynamicThreatHosts(setOf("evil-badware.example"))
            assertTrue(SafeBrowsingPolicy.isThreatUrl("https://sub.evil-badware.example/payload"))
            assertFalse(SafeBrowsingPolicy.isThreatUrl("https://safe.example"))
        } finally {
            SafeBrowsingPolicy.updateDynamicThreatHosts(emptySet())
        }
    }
}

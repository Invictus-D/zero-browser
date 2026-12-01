package org.zero.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPowerPolicyTest {

    @Test
    fun idleTabDoesNotKeepTheDisplayAwake() {
        assertFalse(BrowserPowerPolicy.shouldKeepScreenOn(isFullscreen = false, isActiveTabPlayingMedia = false))
    }

    @Test
    fun activeTabMediaPlaybackKeepsTheDisplayAwake() {
        assertTrue(BrowserPowerPolicy.shouldKeepScreenOn(isFullscreen = false, isActiveTabPlayingMedia = true))
    }

    @Test
    fun fullscreenVideoKeepsTheDisplayAwake() {
        assertTrue(BrowserPowerPolicy.shouldKeepScreenOn(isFullscreen = true, isActiveTabPlayingMedia = false))
    }
}

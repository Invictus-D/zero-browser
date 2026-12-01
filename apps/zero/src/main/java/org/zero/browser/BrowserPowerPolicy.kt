package org.zero.browser

/** Keeps the display awake for fullscreen video or active media playback on the visible tab. */
internal object BrowserPowerPolicy {
    fun shouldKeepScreenOn(isFullscreen: Boolean, isActiveTabPlayingMedia: Boolean = false): Boolean =
        isFullscreen || isActiveTabPlayingMedia
}

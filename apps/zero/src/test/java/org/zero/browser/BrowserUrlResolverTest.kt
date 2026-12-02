package org.zero.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserUrlResolverTest {

    @Test
    fun explicitHttpAndHttpsUrlsArePreserved() {
        assertEquals(
            "http://example.com/path?q=one",
            BrowserUrlResolver.resolve("http://example.com/path?q=one", "google")
        )
        assertEquals(
            "https://example.com/path",
            BrowserUrlResolver.resolve("https://example.com/path", "google")
        )
    }

    @Test
    fun bareDottedHostBecomesHttpsUrl() {
        assertEquals(
            "https://example.com:8443/path",
            BrowserUrlResolver.resolve("example.com:8443/path", "google")
        )
    }

    @Test
    fun textContainingSpacesIsSubmittedToSelectedSearchEngine() {
        assertEquals(
            "https://www.google.com/search?q=zero+browser+test",
            BrowserUrlResolver.resolve("zero browser test", "google")
        )
        assertEquals(
            "https://search.brave.com/search?q=zero+browser",
            BrowserUrlResolver.resolve("zero browser", "brave")
        )
    }

    @Test
    fun dottedTextWithSpacesRemainsASearchQuery() {
        assertEquals(
            "https://duckduckgo.com/?q=example.com+privacy",
            BrowserUrlResolver.resolve("example.com privacy", "duckduckgo")
        )
    }

    @Test
    fun invalidExplicitUrlsAreRejected() {
        assertNull(BrowserUrlResolver.resolve("https://", "google"))
        assertNull(BrowserUrlResolver.resolve("https://bad host/path", "google"))
        assertNull(BrowserUrlResolver.resolve("ftp://example.com/file", "google"))
    }

    @Test
    fun blankInputIsRejected() {
        assertNull(BrowserUrlResolver.resolve("   ", "google"))
    }

    @Test
    fun formatDisplayHostStripsSchemeWwwPortAndPath() {
        assertEquals(
            "example.com",
            BrowserUrlResolver.formatDisplayHost("https://www.example.com/some/long/path?x=1#top")
        )
        assertEquals(
            "docs.example.org",
            BrowserUrlResolver.formatDisplayHost("http://docs.example.org:8080/guide")
        )
        assertEquals(
            "www.com",
            BrowserUrlResolver.formatDisplayHost("https://www.com/home")
        )
        assertEquals(
            "",
            BrowserUrlResolver.formatDisplayHost("about:blank")
        )
        assertEquals(
            "",
            BrowserUrlResolver.formatDisplayHost("  ")
        )
    }

    @Test
    fun formatDisplayHostMitigatesIdnHomographAndBidiSpoofing() {
        // Cyrillic 'а' (U+0430) mixed with Latin 'pple.com' -> Punycode xn--...
        val spoofed = "https://\u0430pple.com/login"
        val displayed = BrowserUrlResolver.formatDisplayHost(spoofed)
        org.junit.Assert.assertTrue(
            "Expected Punycode xn-- prefix for homograph host, got: $displayed",
            displayed.startsWith("xn--")
        )

        // Bidi override characters must be stripped
        assertEquals(
            "example.com",
            BrowserUrlResolver.formatDisplayHost("https://\u202Eexample.com\u202C/path")
        )
    }

    @Test
    fun youTubeHostsSelectNativeWebKitUserAgent() {
        org.junit.Assert.assertTrue(BrowserUrlResolver.isYouTubeHost("https://m.youtube.com/watch?v=dQw4w9WgXcQ"))
        org.junit.Assert.assertTrue(BrowserUrlResolver.isYouTubeHost("https://www.youtube-nocookie.com/embed/abc"))
        org.junit.Assert.assertTrue(BrowserUrlResolver.isYouTubeHost("https://youtu.be/abc"))
        org.junit.Assert.assertFalse(BrowserUrlResolver.isYouTubeHost("https://example.com/youtube.com"))

        assertEquals(
            "webkit-mobile",
            BrowserUrlResolver.selectUserAgent(
                url = "https://m.youtube.com/watch?v=1",
                desktopSite = false,
                mobileDefaultUa = "chrome-mobile",
                desktopDefaultUa = "chrome-desktop",
                mobileWebKitUa = "webkit-mobile",
                desktopWebKitUa = "webkit-desktop"
            )
        )
        assertEquals(
            "webkit-desktop",
            BrowserUrlResolver.selectUserAgent(
                url = "https://www.youtube.com/watch?v=1",
                desktopSite = true,
                mobileDefaultUa = "chrome-mobile",
                desktopDefaultUa = "chrome-desktop",
                mobileWebKitUa = "webkit-mobile",
                desktopWebKitUa = "webkit-desktop"
            )
        )
        assertEquals(
            "chrome-mobile",
            BrowserUrlResolver.selectUserAgent(
                url = "https://example.com",
                desktopSite = false,
                mobileDefaultUa = "chrome-mobile",
                desktopDefaultUa = "chrome-desktop",
                mobileWebKitUa = "webkit-mobile",
                desktopWebKitUa = "webkit-desktop"
            )
        )
    }
}

package org.zero.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserSessionPolicyTest {

    @Test
    fun privateAndPopupTabsAreNeverIncludedInRestoredSession() {
        val urls = BrowserSessionPolicy.restorableUrls(
            listOf(
                BrowserSessionTab("https://normal.example", false, false, false),
                BrowserSessionTab("https://private.example", true, false, false),
                BrowserSessionTab("https://popup.example", false, true, false)
            )
        )

        assertEquals(listOf("https://normal.example"), urls)
    }

    @Test
    fun homeTabsRestoreAsBlankRatherThanReopeningTheirPreviousPage() {
        assertEquals(
            listOf("about:blank"),
            BrowserSessionPolicy.restorableUrls(
                listOf(BrowserSessionTab("https://previous.example", false, false, true))
            )
        )
    }

    @Test
    fun unsupportedOrMalformedUrlsRestoreAsBlank() {
        val urls = listOf(
            BrowserSessionPolicy.restorableUrl("file:///private.txt", false),
            BrowserSessionPolicy.restorableUrl("javascript:alert(1)", false),
            BrowserSessionPolicy.restorableUrl("https://", false),
            BrowserSessionPolicy.restorableUrl(null, false)
        )

        assertEquals(listOf("about:blank", "about:blank", "about:blank", "about:blank"), urls)
    }

    @Test
    fun restorableEntriesRetainBoundedStateOnlyForNormalWebTabs() {
        val validState = "AQIDBA=="
        val oversizedState = "A".repeat(BrowserSessionPolicy.MAX_TAB_STATE_BYTES * 2 + 10)
        val entries = BrowserSessionPolicy.restorableEntries(
            listOf(
                BrowserSessionTab("https://normal.example", false, false, false, validState),
                BrowserSessionTab("https://big.example", false, false, false, oversizedState),
                BrowserSessionTab("https://private.example", true, false, false, validState),
                BrowserSessionTab("https://home.example", false, false, true, validState)
            )
        )

        assertEquals(3, entries.size)
        assertEquals(RestorableSessionEntry("https://normal.example", validState), entries[0])
        assertEquals(RestorableSessionEntry("https://big.example", null), entries[1])
        assertEquals(RestorableSessionEntry("about:blank", null), entries[2])
    }
}

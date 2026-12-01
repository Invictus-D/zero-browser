package org.zero.browser

import java.net.URI

internal data class BrowserSessionTab(
    val url: String?,
    val isPrivate: Boolean,
    val isPopup: Boolean,
    val isHome: Boolean,
    val savedStateBase64: String? = null
)

internal data class RestorableSessionEntry(
    val url: String,
    val savedStateBase64: String?
)

internal object BrowserSessionPolicy {

    const val MAX_TAB_STATE_BYTES = 1024 * 1024

    fun restorableUrls(tabs: List<BrowserSessionTab>): List<String> =
        restorableEntries(tabs).map { it.url }

    fun restorableEntries(tabs: List<BrowserSessionTab>): List<RestorableSessionEntry> =
        tabs.filterNot { it.isPrivate || it.isPopup }
            .map { tab ->
                val url = restorableUrl(tab.url, tab.isHome)
                val state = if (url == "about:blank") null else sanitizeSavedState(tab.savedStateBase64)
                RestorableSessionEntry(url, state)
            }

    internal fun sanitizeSavedState(rawState: String?): String? {
        val trimmed = rawState?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (trimmed.length <= MAX_TAB_STATE_BYTES * 2) trimmed else null
    }

    internal fun restorableUrl(rawUrl: String?, isHome: Boolean): String {
        if (isHome) return "about:blank"
        val candidate = rawUrl?.takeIf { it.isNotBlank() } ?: return "about:blank"
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return "about:blank"
        return if (uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()) {
            candidate
        } else {
            "about:blank"
        }
    }
}

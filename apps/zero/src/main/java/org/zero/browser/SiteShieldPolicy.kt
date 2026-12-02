package org.zero.browser

import android.content.SharedPreferences
import org.json.JSONObject
import java.net.URI

internal data class SiteShieldOverride(
    val shieldsUp: Boolean = true,
    val adblockEnabled: Boolean? = null,
    val fingerprintingReductionEnabled: Boolean? = null,
    val webRtcMode: String? = null,
    val httpsFirstEnabled: Boolean? = null
)

/**
 * Per-site privacy shield overrides stored in `zero_site_shields` SharedPreferences.
 */
internal object SiteShieldPolicy {

    const val PREFS_NAME = "zero_site_shields"
    private const val KEY_PREFIX = "shield:"

    fun normalizeHost(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.trimEnd('.').orEmpty()
        if (host.isBlank()) return null
        return if (host.startsWith("www.") && host.indexOf('.', 4) > 4) {
            host.substring(4)
        } else {
            host
        }
    }

    fun loadOverride(prefs: SharedPreferences, rawUrl: String?): SiteShieldOverride? {
        val host = normalizeHost(rawUrl) ?: return null
        val raw = prefs.getString(KEY_PREFIX + host, null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            SiteShieldOverride(
                shieldsUp = obj.optBoolean("shieldsUp", true),
                adblockEnabled = if (obj.has("adblock")) obj.getBoolean("adblock") else null,
                fingerprintingReductionEnabled = if (obj.has("fp")) obj.getBoolean("fp") else null,
                webRtcMode = if (obj.has("webrtc")) obj.getString("webrtc") else null,
                httpsFirstEnabled = if (obj.has("httpsFirst")) obj.getBoolean("httpsFirst") else null
            )
        }.getOrNull()
    }

    fun saveOverride(prefs: SharedPreferences, host: String, override: SiteShieldOverride?) {
        val key = KEY_PREFIX + host.lowercase()
        if (override == null ||
            (override.shieldsUp &&
                override.adblockEnabled == null &&
                override.fingerprintingReductionEnabled == null &&
                override.webRtcMode == null &&
                override.httpsFirstEnabled == null)
        ) {
            prefs.edit().remove(key).apply()
            return
        }
        val obj = JSONObject().put("shieldsUp", override.shieldsUp)
        override.adblockEnabled?.let { obj.put("adblock", it) }
        override.fingerprintingReductionEnabled?.let { obj.put("fp", it) }
        override.webRtcMode?.let { obj.put("webrtc", it) }
        override.httpsFirstEnabled?.let { obj.put("httpsFirst", it) }
        prefs.edit().putString(key, obj.toString()).apply()
    }

    fun effectiveAdblock(globalEnabled: Boolean, override: SiteShieldOverride?): Boolean {
        if (override == null) return globalEnabled
        if (!override.shieldsUp) return false
        return override.adblockEnabled ?: globalEnabled
    }

    fun effectiveFingerprinting(globalEnabled: Boolean, override: SiteShieldOverride?): Boolean {
        if (override == null) return globalEnabled
        if (!override.shieldsUp) return false
        return override.fingerprintingReductionEnabled ?: globalEnabled
    }

    fun effectiveWebRtcMode(globalMode: String, override: SiteShieldOverride?): String {
        if (override == null) return globalMode
        if (!override.shieldsUp) return WebRtcPrivacyPolicy.MODE_ALLOW
        return override.webRtcMode ?: globalMode
    }

    fun effectiveHttpsFirst(globalEnabled: Boolean, override: SiteShieldOverride?): Boolean {
        if (override == null) return globalEnabled
        if (!override.shieldsUp) return false
        return override.httpsFirstEnabled ?: globalEnabled
    }
}

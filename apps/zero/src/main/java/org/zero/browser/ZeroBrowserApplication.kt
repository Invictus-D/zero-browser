package org.zero.browser

import org.wpewebkit.WPEApplication
import org.wpewebkit.WPEApplication.ProcessKind
import org.wpewebkit.wpeview.WebContext
import android.net.Uri
import com.google.android.material.color.DynamicColors

class ZeroBrowserApplication : WPEApplication() {

    lateinit var browserContext: WebContext
        private set

    override fun onCreate() {
        super.onCreate()
        if (processKind == ProcessKind.MAIN) {
            val savedTheme = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
                .getString("theme_mode", "system")
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                when (savedTheme) {
                    "light" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                    "dark" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                    else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
            )
            DynamicColors.applyToActivitiesIfAvailable(this)

            browserContext = WebContext(this, false, false)

            val privacyPreferences = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
            val trackingPreventionEnabled = privacyPreferences.getBoolean(
                "tracking_prevention_enabled",
                true
            )
            browserContext.setTrackingPreventionEnabled(trackingPreventionEnabled)
            applyCookiePolicy(browserContext)
            applyLanguagePolicy(browserContext)
            refreshNotificationPermissions()
            FilterUpdateScheduler.schedule(this)
        }
    }
    fun applyCookiePolicy(context: WebContext) {
        val selected = getSharedPreferences(
            "zero_browser_settings", MODE_PRIVATE
        ).getString("cookie_policy", "no_third_party")

        val policy = when (selected) {
            "always" ->
                org.wpewebkit.wpeview.CookieManager.CookieAcceptPolicy.AcceptAlways
            "never" ->
                org.wpewebkit.wpeview.CookieManager.CookieAcceptPolicy.AcceptNever
            else ->
                org.wpewebkit.wpeview.CookieManager.CookieAcceptPolicy.AcceptNoThirdParty
        }

        context.getCookieManager().setCookieAcceptPolicy(policy)
    }

    fun applyLanguagePolicy(context: WebContext) {
        val prefs = getSharedPreferences("zero_browser_settings", MODE_PRIVATE)
        val standardize = prefs.getBoolean("fingerprinting_reduction_enabled", true) &&
            prefs.getBoolean("standardize_language_enabled", true)
        context.setPreferredLanguageOverride(
            if (standardize) arrayOf("en-US", "en") else null
        )
    }

    fun refreshNotificationPermissions() {
        if (!::browserContext.isInitialized) return

        val preferences = getSharedPreferences(
            "zero_website_permissions",
            MODE_PRIVATE
        )

        val allowed = mutableListOf<Uri>()
        val denied = mutableListOf<Uri>()

        preferences.all.forEach { (key, value) ->
            if (key.startsWith("notifications:") && value is Boolean) {
                val origin = runCatching {
                    Uri.parse(key.removePrefix("notifications:"))
                }.getOrNull() ?: return@forEach

                if (value) allowed.add(origin) else denied.add(origin)
            }
        }

        browserContext.setNotificationPermissions(allowed, denied)
    }

}

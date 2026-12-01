package org.zero.browser

import org.wpewebkit.wpeview.WPEPermissionRequest

/** Maps WebKit media resources to Android runtime permissions and per-origin decisions. */
internal object BrowserMediaPermissionPolicy {

    fun requiredAndroidPermissions(resources: Set<String>): List<String> = buildList {
        if (WPEPermissionRequest.RESOURCE_CAMERA in resources) add("android.permission.CAMERA")
        if (WPEPermissionRequest.RESOURCE_MICROPHONE in resources) add("android.permission.RECORD_AUDIO")
    }

    fun isExplicitlyBlocked(decisions: Map<String, Boolean?>): Boolean =
        decisions.values.any { it == false }

    fun isExplicitlyAllowed(decisions: Map<String, Boolean?>): Boolean =
        decisions.isNotEmpty() && decisions.values.all { it == true }
}
